/*
 * Copyright (c) 2026 ECAT Team
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.ecat.integration.SaimosenIntegration.ConfigFlows;

import com.ecat.core.ConfigFlow.AbstractConfigFlow;
import com.ecat.core.ConfigFlow.ConfigFlowResult;
import com.ecat.core.ConfigFlow.ConfigSchema;
import com.ecat.core.ConfigFlow.ConfigItem.BooleanConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.EnumConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.NumericConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.TextConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.YamlConfigItem;
import com.ecat.core.ConfigFlow.FlowContext;
import com.ecat.core.ConfigEntry.ConfigEntryRegistry;
import com.ecat.core.ConfigEntry.SourceType;
import com.ecat.core.Utils.DateTimeUtils;
import com.ecat.integration.ModbusIntegration.ConfigSchemas.ModbusCommTypeSchema;
import com.ecat.integration.ModbusIntegration.ConfigSchemas.ModbusRtuCommConfigSchema;
import com.ecat.integration.ModbusIntegration.ConfigSchemas.ModbusTcpCommConfigSchema;
import com.ecat.integration.SaimosenIntegration.SMS8240Device;
import com.ecat.integration.SaimosenIntegration.SMS8700BetaDevice;
import com.ecat.integration.SaimosenIntegration.SaimosenIntegration;
import com.ecat.integration.SaimosenIntegration.SmsDeviceBase;
import com.ecat.integration.SerialIntegration.ConfigSchemas.SerialCommConfigSchema;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Saimosen 设备配置流程
 * <p>
 * 流程步骤：user -> device_config -> device_mode_config -> [qc_config] -> protocol_select -> comm_config -> final_confirm
 * <ul>
 *   <li>device_config: 设备基本配置（类型、序列号）</li>
 *   <li>device_mode_config: 设备型号选择 + 采集间隔（单型号类按机型分档预填：SMS8700 出厂档 10s；多型号类选型前无法分档，预填通用默认 5s）</li>
 *   <li>qc_config: 质控仪专用配置（采样管长度），仅选择质控仪时出现</li>
 *   <li>protocol_select: 选择 Modbus 协议类型（RTU/TCP）</li>
 *   <li>comm_config: 根据协议类型动态显示 RTU 或 TCP 通讯配置</li>
 *   <li>final_confirm: 确认并创建配置条目</li>
 * </ul>
 *
 * @author coffee
 */
public class SaimosenConfigFlow extends AbstractConfigFlow {

    /** 厂商名称 */
    private static final String VENDOR = "saimosen";

    /** 流程类型标识 */
    private static final String FLOW_TYPE = "saimosen-device-config";

    /** 质控仪设备类型标识 */
    private static final String QC_CLASS = "air.monitor.qc";

    /** 采样管设备类型标识 */
    private static final String SAMPLE_TUBE_CLASS = "sample.tube";

    /** 颗粒物零点校验仪设备类型标识（SMS8240 双路机型下有独立的流量配置步）。 */
    private static final String PM_ZERO_CHECK_CLASS = "air.monitor.pm.qc";

    /** 颗粒物监测仪设备类型标识（SMS8700 / SMS8700Beta 两型号）。 */
    private static final String PM_CLASS = "air.monitor.pm";

    public SaimosenConfigFlow() {
        super();

        registerStepUser("user", "配置 Saimosen 设备", this::stepUser);
        registerStepReconfigure("reconfigure", "重新配置 Saimosen 设备", this::stepReconfigure);

        registerStep("device_config", this::stepDeviceConfig, "设备配置");
        registerStep("device_mode_config", this::stepDeviceModeConfig, "设备型号选择");
        registerStep("flow_config", this::stepFlowConfig, "流量单位配置");
        registerStep("qc_config", this::stepQcConfig, "质控仪配置");
        registerStep("tube_config", this::stepTubeConfig, "采样管配置");
        registerStep("protocol_select", this::stepProtocolSelect, "协议选择");
        registerStep("comm_config", this::stepCommConfig, "通讯配置");
        registerStep("final_confirm", this::stepFinalConfirm, "确认配置");
        // IMPORT_FLOW 发现入口已移除：其 discovery（绕过 web schema 预填 entryData）不适合经 air-device-manager 调用，
        // 且跳过 device_config 步致 uniqueId 不被生成（null uniqueId，见 bug-record-20260727-193500 + 框架 uniqueId 守卫）。
        // 设备创建统一走 USER flow（device_config 步设 uniqueId）。
    }

    // ========== 入口步骤处理器 ==========

    private ConfigFlowResult stepUser(Map<String, Object> userInput, FlowContext context) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("user", createWelcomeSchema(), new HashMap<>());
        }
        return showForm("device_config", createDeviceBasicSchema(), new HashMap<>());
    }

    private ConfigFlowResult stepReconfigure(Map<String, Object> userInput, FlowContext context) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("reconfigure", createReconfigureSchema(), new HashMap<>());
        }
        return showForm("device_config", createDeviceBasicSchema(), new HashMap<>());
    }

    // ========== 步骤处理器 ==========

    private ConfigFlowResult stepDeviceConfig(Map<String, Object> userInput) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("device_config", createDeviceBasicSchema(), new HashMap<>());
        }
        ConfigSchema schema = createDeviceBasicSchema();
        Map<String, Object> errors = schema.validate(userInput);
        if (!errors.isEmpty()) {
            return showForm("device_config", schema, errors);
        }
        context.getEntryData().putAll(userInput);
        context.getEntryData().put("vendor", VENDOR);
        // 尽早生成并排重 uniqueId：SN 在本步提交即唯一确定 uniqueId，提前暴露重名冲突，
        // 避免用户填完型号/通讯配置到最后才发现冲突（原则：setEntryUniqueId 越早越好，排重要早）。
        try {
            context.setEntryUniqueId(generateUniqueId(), getSourceType() == SourceType.RECONFIGURE);
        } catch (ConfigEntryRegistry.DuplicateUniqueIdException e) {
            errors.put("sn", "该序列号对应的设备已存在，请修改序列号");
            return showForm("device_config", schema, errors);
        }
        // 根据设备类型自动设置硬件型号
        String deviceClass = (String) userInput.get("class");
//        String model = SaimosenIntegration.classToModel(deviceClass);
//        if (model != null) {
//            context.getEntryData().put("model", model);
//        }
        // 质控仪需要额外配置采样管长度
//        if (QC_CLASS.equals(userInput.get("class"))) {
//            return showForm("qc_config", createQcConfigSchema(), new HashMap<>());
//        }
//        return showForm("protocol_select", new ModbusCommTypeSchema().createSchema(), new HashMap<>());
        return showForm("device_mode_config", createDeviceModeBasicSchema(deviceClass), new HashMap<>());
    }

    /**
     * 设备型号选择步骤 - 选择设备型号（根据设备类型）
     */
    private ConfigFlowResult stepDeviceModeConfig(Map<String, Object> userInput) {
        Map<String, Object> deviceClassData = getStepData("device_config");
        String deviceClass = (String) deviceClassData.get("class");
        ConfigSchema modeSchema = createDeviceModeBasicSchema(deviceClass);
        if (userInput == null || userInput.isEmpty()) {
            return showForm("device_mode_config", modeSchema, new HashMap<>());
        }
        Map<String, Object> modeErrors = modeSchema.validate(userInput);
        if (!modeErrors.isEmpty()) {
            return showForm("device_mode_config", modeSchema, modeErrors);
        }
        // 将 model 和 name 保存到 entryData（此步骤的 schema 包含这两个字段）
        context.getEntryData().put("model", userInput.get("model"));
        context.getEntryData().put("name", userInput.get("name"));
        // 采集间隔（顶层键，与运行时 load 读端一致）：用户清空可选项时不落键，
        // 设备侧按机型档回退（SMS8700 出厂 10s / 其余 5s），表单所见=运行时所得
        Object pollIntervalSec = userInput.get("poll_interval_sec");
        if (pollIntervalSec != null && !pollIntervalSec.toString().trim().isEmpty()) {
            context.getEntryData().put("poll_interval_sec", pollIntervalSec);
        }
        // SMS8240 双路零点校验仪：仪表流量单位由现场设定（协议只写"单位同仪表"），
        // 平台必须显式收集，否则物理属性无从声明真实单位、逻辑层换算会静默错档
        if (PM_ZERO_CHECK_CLASS.equals(deviceClass)
                && SMS8240Device.MODEL.equals(userInput.get("model"))) {
            return showForm("flow_config", createFlowConfigSchema(), new HashMap<>());
        }
        // 质控仪需要额外配置采样管长度和内径
        if (QC_CLASS.equals(deviceClass)) {
            return showForm("qc_config", createQcConfigSchema(), new HashMap<>());
        }
        // 采样管需要额外配置采样管长度和内径
        if (SAMPLE_TUBE_CLASS.equals(deviceClass)) {
            return showForm("tube_config", createTubeConfigSchema(), new HashMap<>());
        }
        ConfigSchema protocolSchema = null;
        if (SaimosenIntegration.getProtocolByMode((String) userInput.get("model")).equals(SaimosenIntegration.Protocol.MODBUS.name())) {
            protocolSchema = new ModbusCommTypeSchema().createSchema();
        } else if (SaimosenIntegration.getProtocolByMode((String) userInput.get("model")).equals(SaimosenIntegration.Protocol.SERIAL.name())) {
            protocolSchema = createSerialCommSchema((String) userInput.get("model"));
        }
        return showForm("protocol_select", protocolSchema, new HashMap<>());
    }
    /**
     * 颗粒物零点校验仪（SMS8240）专用配置步骤 - 仪表流量单位与启动回正开关。
     *
     * <p>协议 只规定"单位同仪表"，板子不做换算；平台把用户所选单位的原始 float
     * 声明为物理属性单位，再由逻辑层统一换算到 L/min。填错单位=流量读数整体错档，
     * 因此本步必填并在说明中给出 m³/h ↔ L/min 的换算式。
     */
    private ConfigFlowResult stepFlowConfig(Map<String, Object> userInput) {
        ConfigSchema schema = createFlowConfigSchema();
        if (userInput == null || userInput.isEmpty()) {
            return showForm("flow_config", schema, new HashMap<>());
        }
        Map<String, Object> errors = schema.validate(userInput);
        if (!errors.isEmpty()) {
            return showForm("flow_config", schema, errors);
        }
        context.getEntryData().put("flow_unit", userInput.get("flow_unit"));
        Object restoreOpen = userInput.get("restore_open_on_start");
        if (restoreOpen != null && !restoreOpen.toString().trim().isEmpty()) {
            context.getEntryData().put("restore_open_on_start", Boolean.valueOf(restoreOpen.toString()));
        }
        // SMS8240 仅支持 Modbus（RTU/TCP），直接进入协议类型选择
        return showForm("protocol_select", new ModbusCommTypeSchema().createSchema(), new HashMap<>());
    }

    /**
     * 质控仪专用配置步骤 - 采样管长度
     */
    private ConfigFlowResult stepQcConfig(Map<String, Object> userInput) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("qc_config", createQcConfigSchema(), new HashMap<>());
        }
        ConfigSchema schema = createQcConfigSchema();
        Map<String, Object> errors = schema.validate(userInput);
        if (!errors.isEmpty()) {
            return showForm("qc_config", schema, errors);
        }
        // 将采样管参数嵌套到 device_settings map 中，避免污染 entryData 顶层
        Map<String, Object> deviceSettings = new HashMap<>();
        Object tubeLengthObj = userInput.get("sampling_tube_length");
        if (tubeLengthObj != null) {
            deviceSettings.put("sampling_tube_length", Double.parseDouble(tubeLengthObj.toString()));
        }
        Object tubeDiameterObj = userInput.get("sampling_tube_inner_diameter");
        if (tubeDiameterObj != null) {
            deviceSettings.put("sampling_tube_inner_diameter", Double.parseDouble(tubeDiameterObj.toString()));
        }
        context.getEntryData().put("device_settings", deviceSettings);
        String model = (String) context.getEntryData().get("model");
        ConfigSchema protocolSchema = null;
        if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.MODBUS.name())) {
            protocolSchema = new ModbusCommTypeSchema().createSchema();
        } else if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.SERIAL.name())) {
            protocolSchema = createSerialCommSchema(model);
        }
        return showForm("protocol_select", protocolSchema, new HashMap<>());
    }

    /**
     * 采样管专用配置步骤 - 采样管长度和内径
     */
    private ConfigFlowResult stepTubeConfig(Map<String, Object> userInput) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("tube_config", createTubeConfigSchema(), new HashMap<>());
        }
        ConfigSchema schema = createTubeConfigSchema();
        Map<String, Object> errors = schema.validate(userInput);
        if (!errors.isEmpty()) {
            return showForm("tube_config", schema, errors);
        }
        Map<String, Object> deviceSettings = new HashMap<>();
        Object tubeLengthObj = userInput.get("tube_length");
        Object tubeDiameterObj = userInput.get("tube_inner_diameter");
        if (tubeLengthObj != null) {
            deviceSettings.put("tube_length", Double.parseDouble(tubeLengthObj.toString()));
        } else {
            deviceSettings.put("tube_length", 4.5);
        }
        if (tubeDiameterObj != null) {
            deviceSettings.put("tube_inner_diameter", Double.parseDouble(tubeDiameterObj.toString()));
        } else {
            deviceSettings.put("tube_inner_diameter", 0.03);
        }
        context.getEntryData().put("device_settings", deviceSettings);
        String model = (String) context.getEntryData().get("model");
        ConfigSchema protocolSchema = null;
        if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.MODBUS.name())) {
            protocolSchema = new ModbusCommTypeSchema().createSchema();
        } else if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.SERIAL.name())) {
            protocolSchema = createSerialCommSchema(model);
        }
        return showForm("protocol_select", protocolSchema, new HashMap<>());
    }

    private ConfigFlowResult stepProtocolSelect(Map<String, Object> userInput) {
        String model = (String) context.getEntryData().get("model");
        ConfigSchema protocolSchema = null;
        if (userInput == null || userInput.isEmpty()) {
            if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.MODBUS.name())) {
                protocolSchema = new ModbusCommTypeSchema().createSchema();
            } else if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.SERIAL.name())) {
                protocolSchema = createSerialCommSchema(model);
            }
            return showForm("protocol_select", protocolSchema, new HashMap<>());
        }
        if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.MODBUS.name())) {
            ConfigSchema schema = new ModbusCommTypeSchema().createSchema();
            Map<String, Object> errors = schema.validate(userInput);
            if (!errors.isEmpty()) {
                return showForm("protocol_select", schema, errors);
            }
            // 保存选择的协议类型
            context.getEntryData().putAll(userInput);
            // 根据协议类型选择通讯配置 Schema
            String protocol = (String) userInput.get("modbus_protocol");
            return showForm("comm_config", createCommConfigSchema(protocol), new HashMap<>());
        }else if (SaimosenIntegration.getProtocolByMode(model).equals(SaimosenIntegration.Protocol.SERIAL.name())) {
            ConfigSchema schema = createSerialCommSchema(model);
            Map<String, Object> errors = schema.validate(userInput);
            if (!errors.isEmpty()) {
                return showForm("comm_config", schema, errors);
            }
            context.getEntryData().put("comm_settings", userInput);
            return showForm("final_confirm", createFinalConfirmSchema(), new HashMap<>());
        }else{
            return showForm("protocol_select", protocolSchema, new HashMap<>());
        }

    }

    private ConfigFlowResult stepCommConfig(Map<String, Object> userInput) {
        String protocol = (String) context.getEntryData().getOrDefault("modbus_protocol", "RTU");
        ConfigSchema schema = createCommConfigSchema(protocol);
        if (userInput == null || userInput.isEmpty()) {
            return showForm("comm_config", schema, new HashMap<>());
        }
        applyDefaultSlaveIdIfAbsent(userInput);
        Map<String, Object> errors = schema.validate(userInput);
        if (!errors.isEmpty()) {
            return showForm("comm_config", schema, errors);
        }
        persistCommSettings(userInput);
        return showForm("final_confirm", createFinalConfirmSchema(), new HashMap<>());
    }

    private ConfigFlowResult stepFinalConfirm(Map<String, Object> userInput) {
        if (userInput == null || userInput.isEmpty()) {
            return showForm("final_confirm", createFinalConfirmSchema(), new HashMap<>());
        }
        Boolean confirmed = userInput.get("confirmed") != null
            ? Boolean.valueOf(userInput.get("confirmed").toString()) : false;
        if (!confirmed) {
            Map<String, Object> errorMap = new HashMap<>();
            errorMap.put("confirmed", "请确认配置信息");
            return showForm("final_confirm", createFinalConfirmSchema(), errorMap);
        }

        context.getEntryData().put("flow_type", FLOW_TYPE);
        context.getEntryData().put("created_at", DateTimeUtils.now());

        // uniqueId 已在 device_config 步提交 SN 后尽早生成并排重（setEntryUniqueId 越早越好），此处不再重复设置。
        String title = (String) context.getEntryData().getOrDefault("name", "Saimosen设备");
        context.setEntryTitle(title);

        return createEntry();
    }


    // ========== Schema 创建方法 ==========

    private ConfigSchema createWelcomeSchema() {
        return new ConfigSchema()
            .addField(new TextConfigItem("welcome", false,
                "欢迎使用 Saimosen 设备配置向导！\n\n本向导将帮助您配置 Saimosen 系列环境监测设备。\n"
                        + "Modbus 机型支持 RTU (RS485) 和 TCP。\n"
                        + "四气态 V2（SMS8200V2 / SMS8300V2 / SMS8400V2 / SMS8500V2）、SMS8600V2 以及 SMS8700Beta 使用串口 ASCII 协议。")
                .displayName("欢迎"));
    }

    private ConfigSchema createReconfigureSchema() {
        return new ConfigSchema()
            .addField(new TextConfigItem("reconfigure_info", false,
                "您正在重新配置 Saimosen 设备。\n\n请修改需要更改的配置项。")
                .displayName("重新配置"));
    }

    /**
     * 创建设备基本配置 Schema
     * <p>
     * 包含设备类型（class）、序列号。
     * 采集间隔不在此步：渲染时 model 未知无法分档，字段由 device_mode_config 步按机型预填。
     * 采样管长度在选择质控仪后由 qc_config 步骤收集。
     */
    private ConfigSchema createDeviceBasicSchema() {
        // reconfigure 时 SN 只读：身份（uniqueId）不可变，防止用户误改 SN 导致 generateUniqueId 重算出不同 uniqueId。
        // 新建时 SN 可写但必填（见下方 sn 字段 required=true）。
        boolean isReconfigure = getSourceType() == SourceType.RECONFIGURE;
        return new ConfigSchema()
            .addField(new TextConfigItem("class_type_label", false,
                "请选择设备类型。支持校准器、质控仪、分析仪等多种 Saimosen 环境监测设备。")
                .displayName("设备类型说明"))
            .addField(new EnumConfigItem("class", true, "air.monitor.calibrator")
                .displayName("设备类型")
                .addOption("air.monitor.calibrator", "校准器")
                .addOption("air.monitor.qc", "质控仪")
                .addOption("power.supply.stabilizer", "智能稳压电源")
                .addOption("sample.tube", "采样管")
                .addOption("air.monitor.pm", "颗粒物监测仪")
                .addOption("air.monitor.pm.qc", "颗粒物零点校验仪")
                .addOption("air.monitor.o3", "O3 分析仪")
                .addOption("air.monitor.no2", "NO2 分析仪")
                .addOption("air.monitor.co", "CO 分析仪")
                .addOption("air.monitor.so2", "SO2 分析仪")
                .buildValidator())
            .addField(new TextConfigItem("sn", true)
                .displayName("序列号")
                .readOnly(isReconfigure));
    }

    /**
     * 创建质控仪专用配置 Schema（采样管长度）
     */
    private ConfigSchema createQcConfigSchema() {
        return new ConfigSchema()
            .addField(new TextConfigItem("qc_config_label", false,
                "质控仪需要配置采样管参数，请填写实际使用参数。")
                .displayName("质控仪配置说明"))
            .addField(new TextConfigItem("sampling_tube_length", true, "4.5")
                .displayName("采样管长度(m)"))
            .addField(new TextConfigItem("sampling_tube_inner_diameter", true, "0.03")
                .displayName("采样管内径(m)"));
    }

    /**
     * 创建 SMS8240 流量配置 Schema。
     *
     * <p>选项值统一使用 {@link LiterFlowUnit#getName()} 的单位符号（与 strings/单位展示同形），
     * 解析端 {@code SMS8240Device.parseFlowUnit} 同时接受符号与枚举名，YAML 可读性与兼容性兼得。
     */
    private ConfigSchema createFlowConfigSchema() {
        return new ConfigSchema()
            .addField(new TextConfigItem("flow_unit_tip", false,
                "请选择仪表实际输出的流量单位（协议 只写\"单位同仪表\"，不做换算）。\n"
                    + "· 1 m³/h ≈ 16.67 L/min；1 L/h ≈ 0.0167 L/min\n"
                    + "· 平台按所选单位换算为 L/min 后在逻辑层统一显示，选错会导致流量整体错档")
                .displayName("流量单位说明"))
            .addField(new EnumConfigItem("flow_unit", true)
                .displayName("仪表流量单位")
                .addOption("L/min", "L/min（升每分钟）")
                .addOption("m³/h", "m³/h（立方米每小时）")
                .addOption("L/h", "L/h（升每小时）")
                .addOption("L/s", "L/s（升每秒）")
                .addOption("ml/min", "ml/min（毫升每分钟）")
                .defaultValue("L/min")
                .buildValidator())
            .addField(new BooleanConfigItem("restore_open_on_start", false, true)
                .displayName("启动时自动恢复贯通"));
    }

    /**
     * 创建采样管专用配置 Schema（采样管长度和内径）
     */
    private ConfigSchema createTubeConfigSchema() {
        return new ConfigSchema()
            .addField(new TextConfigItem("tube_config_label", false,
                "采样管需要配置长度和内径，请填写实际参数。")
                .displayName("采样管配置说明"))
            .addField(new TextConfigItem("tube_length", true, "4.5")
                .displayName("采样管长度(m)"))
            .addField(new TextConfigItem("tube_inner_diameter", true, "0.03")
                .displayName("采样管内径(m)"));
    }
    // ========== 设备型号选择步骤 ==========
    private ConfigSchema createDeviceModeBasicSchema(String deviceClass) {
        String defaultName = "Saimosen设备";
        if(deviceClass.equals("air.monitor.qc")){
            defaultName = "Saimosen质控仪";
        } else if (deviceClass.equals("air.monitor.calibrator")) {
            defaultName = "Saimosen动态气体校准仪";
        } else if (deviceClass.equals("power.supply.stabilizer")) {
            defaultName = "Saimosen智能稳压电源";
        } else if (deviceClass.equals("sample.tube")) {
            defaultName = "Saimosen智能采样管";
        } else if (deviceClass.equals("air.monitor.pm")) {
            defaultName = "Saimosen SMS8700 颗粒物监测仪";
        }else if (deviceClass.equals("air.monitor.pm.qc")) {
            defaultName = "颗粒物零点流量自动质控仪";
        }else if (deviceClass.equals("air.monitor.o3")) {
            defaultName = "Saimosen O3 分析仪";
        }else if (deviceClass.equals("air.monitor.no2")) {
            defaultName = "Saimosen NO2 分析仪";
        }else if (deviceClass.equals("air.monitor.co")) {
            defaultName = "Saimosen CO 分析仪";
        }else if (deviceClass.equals("air.monitor.so2")) {
            defaultName = "Saimosen SO2 分析仪";
        }
        ConfigSchema schema = new ConfigSchema();
        // 质控仪：两套完整协议版本，选型时说明差异
        if (QC_CLASS.equals(deviceClass)) {
            schema.addField(new TextConfigItem("qc_model_tip", false,
                    "型号说明（均为完整质控仪协议，非功能子集）：\n"
                            + "· SMS8910：完整协议 V1，覆盖寄存器 0~232。\n"
                            + "· SMS8910V2：完整协议 V2，覆盖寄存器 0~277；"
                            + "在 V1 全部参数基础上扩展智能稳压电源（233~273）与 V2 追加参数（274~277）。")
                    .displayName("质控仪协议版本说明"));
        }
        if (isGasAnalyzer(deviceClass)) {
            schema.addField(new TextConfigItem("gas_model_tip", false, gasModelTip(deviceClass))
                    .displayName("气态协议版本说明"));
        }
        if (PM_ZERO_CHECK_CLASS.equals(deviceClass)) {
            schema.addField(new TextConfigItem("pm_qc_model_tip", false,
                    "型号说明：\n"
                        + "· SMS8220：单路颗粒物零点校验仪。\n"
                        + "· SMS8240：双路颗粒物零点校验仪；"
                        + "含两路矫正标况/工况流量、两路管路控制（0=贯通、1=关闭）与采集状态；"
                        + "选此型号需填写仪表流量单位。\n"
                        + "· SMS8220V2：颗粒物零点流量自动质控仪（流量/零点质控 Modbus 新协议）；"
                        + "含紧急制动 0x0002、零点质控 0x0003、流量质控 0x0004 与 31 个实时数据寄存器。")
                    .displayName("颗粒物质控型号说明"));
        }
        if (PM_CLASS.equals(deviceClass)) {
            schema.addField(new TextConfigItem("pm_model_tip", false,
                    "型号说明：\n"
                        + "· SMS8700：Modbus RTU 协议。\n"
                        + "· SMS8700Beta：ASCII 串口协议，"
                        + "下一步直接填写串口参数。")
                    .displayName("颗粒物型号说明"));
        }
        // 采集间隔按机型分档预填（字段自 device_config 步挪入本步）：渲染本步时 class 已知，
        // 单型号类型号唯一确定（按该机型分档预填）；多型号类（如 air.monitor.pm 含
        // SMS8700/SMS8700Beta）选型前无法确定档位，预填通用默认 5s，运行时各机型 load()
        // 仍按自身出厂档兜底（SMS8700 缺省/非法回退 10s）。
        // 分档取值经 SmsDeviceBase.defaultPollIntervalSec 单源（与 SMS8700PMDevice.load() 回退档同源）。
        Map<String, String> modelOptions = getDeviceModeOptions(deviceClass);
        String determinedModel = modelOptions.size() == 1
                ? modelOptions.keySet().iterator().next() : null;
        return schema.addField(new EnumConfigItem("model", true)
                .displayName("型号")
                .addOptions(modelOptions)
                .buildValidator())
                .addField(new TextConfigItem("name", true)
                        .displayName("设备名称")
                        .length(1, 50)
                        .setDefaultValue(defaultName))
                .addField(new NumericConfigItem("poll_interval_sec", false,
                                SmsDeviceBase.defaultPollIntervalSec(determinedModel))
                        .displayName("采集间隔(秒)").range(0.01, 60));
    }

    private static boolean isGasAnalyzer(String deviceClass) {
        return "air.monitor.so2".equals(deviceClass)
                || "air.monitor.no2".equals(deviceClass)
                || "air.monitor.o3".equals(deviceClass)
                || "air.monitor.co".equals(deviceClass);
    }

    private static String gasModelTip(String deviceClass) {
        String v1;
        String v2;
        if ("air.monitor.so2".equals(deviceClass)) {
            v1 = "SMS8200";
            v2 = "SMS8200V2";
        } else if ("air.monitor.no2".equals(deviceClass)) {
            v1 = "SMS8300";
            v2 = "SMS8300V2";
        } else if ("air.monitor.o3".equals(deviceClass)) {
            v1 = "SMS8400";
            v2 = "SMS8400V2";
        } else {
            v1 = "SMS8500";
            v2 = "SMS8500V2";
        }
        return "请按现场协议选择型号：\n"
                + "· " + v1 + "：Modbus 协议 V1，下一步选择 RTU 或 TCP，并填写从站号。\n"
                + "· " + v2 + "：ASCII 协议 V2。下一步直接填写串口参数，没有 Modbus 从站号。";
    }
    private Map<String, String> getDeviceModeOptions(String classInfo) {
        return SaimosenIntegration.classToModelMap(classInfo);
    }

    /**
     * 根据协议类型创建通讯配置 Schema。
     * 四气态按机型预填从站号（CO=1 / NO₂=2 / O₃=3 / SO₂=4），reconfigure 时优先回显已保存值。
     *
     * @param protocol 协议类型 ("RTU" 或 "TCP")
     * @return 对应的通讯配置 Schema
     */
    private ConfigSchema createCommConfigSchema(String protocol) {
        double slaveId = resolveSlaveIdDefaultForForm();
        if ("TCP".equals(protocol)) {
            return ModbusTcpCommConfigSchema.builder()
                .slaveId(slaveId)
                .build()
                .createSchema();
        }
        return ModbusRtuCommConfigSchema.builder()
            .slaveId(slaveId)
            .build()
            .createSchema();
    }

    /** SMS8700Beta 串口通讯默认超时（ms）：长帧（fpmset ~250 字节）应答耗时超 500ms 默认档，表单默认提至 600。 */
    private static final int SMS8700BETA_DEFAULT_SERIAL_TIMEOUT_MS = 600;

    private ConfigSchema createSerialCommSchema(String model) {
        if (SMS8700BetaDevice.MODEL.equals(model)) {
            return SerialCommConfigSchema.builder()
                .timeout(SMS8700BETA_DEFAULT_SERIAL_TIMEOUT_MS)
                .build()
                .createSchema();
        }
        return new SerialCommConfigSchema().createSchema();
    }

    private double resolveSlaveIdDefaultForForm() {
        Integer existing = parseSlaveId(existingCommSlaveId());
        if (existing != null) {
            return existing.doubleValue();
        }
        return protocolDefaultSlaveId();
    }

    private int protocolDefaultSlaveId() {
        return SaimosenIntegration.defaultModbusSlaveId(
            (String) context.getEntryData().get("class"));
    }

    private Object existingCommSlaveId() {
        Object comm = context.getEntryData().get("comm_settings");
        if (comm instanceof Map) {
            Map<?, ?> commMap = (Map<?, ?>) comm;
            Object sid = commMap.get("slave_id");
            return sid != null ? sid : commMap.get("slaveId");
        }
        return null;
    }

    private static Integer parseSlaveId(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        String s = v.toString().trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return (int) Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isBlankSlaveId(Object v) {
        return parseSlaveId(v) == null;
    }

    /** 提交时若未填从站号，写入机型默认值（整数），避免 YAML {@code slave_id: null}。 */
    private void applyDefaultSlaveIdIfAbsent(Map<String, Object> userInput) {
        if (isBlankSlaveId(userInput.get("slave_id")) && isBlankSlaveId(userInput.get("slaveId"))) {
            userInput.put("slave_id", protocolDefaultSlaveId());
        }
    }

    private void persistCommSettings(Map<String, Object> userInput) {
        Object raw = userInput.get("slave_id");
        if (raw == null) {
            raw = userInput.get("slaveId");
        }
        Integer slaveId = parseSlaveId(raw);
        if (slaveId != null) {
            userInput.put("slave_id", slaveId);
        }
        context.getEntryData().put("comm_settings", userInput);
    }

    private ConfigSchema createFinalConfirmSchema() {
        // 构建显示数据：排除框架内部字段
        Map<String, Object> displayData = new LinkedHashMap<>();
        displayData.putAll(context.getEntryData());
        displayData.remove("flow_type");
        displayData.remove("created_at");
        // 移除说明性字段
        displayData.remove("class_type_label");
        displayData.remove("qc_config_label");
        displayData.remove("qc_model_tip");
        displayData.remove("gas_model_tip");
        displayData.remove("pm_qc_model_tip");
        displayData.remove("pm_model_tip");
        displayData.remove("flow_unit_tip");

        return new ConfigSchema()
            .addField(new YamlConfigItem("config_summary")
                .displayName("配置详情")
                .setValue(displayData))
            .addField(new BooleanConfigItem("confirmed", true, false)
                .displayName("确认创建配置"));
    }

    // ========== 辅助方法 ==========

    /**
     * 生成唯一标识符：{@code saimosen_{class}_{sn}}，如 {@code saimosen_air.monitor.co_SN001}。
     * <p>class 与 sn 均为必填字段（createDeviceBasicSchema 校验，device_config 步）。
     * 空 SN 场景已从源头消除（新建必填 + 旧空-SN 设备删除重建），此处不保留任何兼容/兜底/默认值逻辑——
     * uniqueId 完全由用户必填输入决定。
     */
    private String generateUniqueId() {
        String deviceClass = (String) context.getEntryData().get("class");
        String sn = (String) context.getEntryData().get("sn");
        return VENDOR + "_" + deviceClass + "_" + sn;
    }
}
