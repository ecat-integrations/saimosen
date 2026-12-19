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

package com.ecat.integration.SaimosenIntegration.ConfigSchemas;

import com.ecat.core.ConfigFlow.ConfigItem.EnumConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.BooleanConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.FloatConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.NumericConfigItem;
import com.ecat.core.ConfigFlow.ConfigItem.TextConfigItem;
import com.ecat.core.ConfigFlow.ConfigSchema;
import com.ecat.core.ConfigFlow.ConfigSchemaProvider;
import com.ecat.integration.SaimosenIntegration.SmsDeviceBase;

/**
 * Saimosen 设备配置 Schema
 * <p>
 * 定义 Saimosen 设备的基本配置字段：
 * <ul>
 *   <li>class - 设备类型（必填，使用 DeviceClasses 枚举值）</li>
 *   <li>name - 设备名称（必填）</li>
 *   <li>sn - 序列号（必填）</li>
 *   <li>vendor - 厂商（自动填充为 "saimosen"）</li>
 *   <li>sampling_tube_length - 采样管长度（可选，QCDevice 专用）</li>
 * </ul>
 *
 * <p>注意：comm_settings 不在此 Schema 中，由 SaimosenConfigFlow 根据用户选择的
 * 协议类型（RTU/TCP）动态选择对应的通讯配置 Schema。
 *
 * @author coffee
 */
public class SaimosenDeviceConfigSchema implements ConfigSchemaProvider {

    @Override
    public ConfigSchema createSchema() {
        return new ConfigSchema()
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
            .addField(new TextConfigItem("name", true).displayName("设备名称").length(1, 50))
            .addField(new TextConfigItem("sn", true).displayName("序列号"))
            .addField(new TextConfigItem("vendor", false).displayName("厂商"))
            // 本 Schema 为 entry 数据的校验面（createDeviceFromEntry），静态构建无 model 上下文，
            // 预填档取通用默认；表单侧按机型分档预填（SMS8700 出厂 10s / 其余 5s）
            // 收敛在 SaimosenConfigFlow.device_mode_config 步，分档单一源为 SmsDeviceBase.defaultPollIntervalSec。
            .addField(new NumericConfigItem("poll_interval_sec", false, SmsDeviceBase.DEFAULT_POLL_INTERVAL_SEC)
                .displayName("采集间隔(秒)").range(0.01, 60))
            .addField(new FloatConfigItem("sampling_tube_length", false)
                .displayName("采样管长度(m)")
                .range(0, 100))
            .addField(new FloatConfigItem("sampling_tube_inner_diameter", false)
                .displayName("采样管内径(m)")
                .range(0, 10))
            // SMS8240 双路颗粒物零点校验仪：仪表流量单位（协议只写"单位同仪表"）
            .addField(new EnumConfigItem("flow_unit", false, "L/min")
                .displayName("仪表流量单位")
                .addOption("L/min")
                .addOption("m³/h")
                .addOption("L/h")
                .addOption("L/s")
                .addOption("ml/min")
                .buildValidator())
            // 平台重启但板子未断电时，板子会停在"关闭"：启动后延迟回正贯通（可关闭）
            .addField(new BooleanConfigItem("restore_open_on_start", false, true)
                .displayName("启动时自动恢复贯通"))
            // SMS8220V2（SMS8220V2Device）：启动后检查球阀位，非安全位（主路开/旁路关）时下发紧急制动（可关闭）
            .addField(new BooleanConfigItem("restore_safe_on_start", false, true)
                .displayName("启动时自动恢复安全流路"));
    }
}
