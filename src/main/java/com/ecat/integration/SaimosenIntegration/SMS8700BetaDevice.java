package com.ecat.integration.SaimosenIntegration;

import java.util.Map;
import java.util.HashMap;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.core.EcatCore;
import com.ecat.core.State.AttributeClass;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.BinaryAttribute;
import com.ecat.core.State.NumericAttribute;
import com.ecat.core.State.TextAttribute;
import com.ecat.core.State.Unit.AirMassUnit;
import com.ecat.core.State.Unit.FrequencyUnit;
import com.ecat.core.State.Unit.LiterFlowUnit;
import com.ecat.core.State.Unit.PressureUnit;
import com.ecat.core.State.Unit.RatioUnit;
import com.ecat.core.State.Unit.TemperatureUnit;
import com.ecat.core.State.Unit.TimeDeltaUnit;
import com.ecat.core.State.Unit.VoltageUnit;
import com.ecat.core.State.Unit.WeightUnit;
import com.ecat.core.State.AQAttribute;
import com.ecat.core.State.AttributeBase;
import com.ecat.core.State.StringSelectAttribute;
import com.ecat.integration.SerialIntegration.SerialPolling;
import com.ecat.integration.SerialIntegration.SerialSource;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlerStrategy;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlingContext;

/**
 * SMS8700Beta 颗粒物（PM10、PM2.5、PM1.0）自动监测仪，ASCII 串口协议。
 * <p>
 * 周期轮询六类命令：实时浓度（{@code fpmchr$}）、仪器状态（{@code fpmtwc$}）、
 * 仪器设置（{@code fpmset$}）、仪器报警（{@code fpmerr$}）、仪器时间（{@code fpmdate$}）、
 * 自动质控结果（{@code fpmget$}），完整响应帧以 {@code $\r\n} 结尾。
 * </p>
 * <p>
 * 另支持按需下发的自动质控命令：{@code fpmaut$}（下发自动质控，仅允许在仪器时间每小时
 * 56~59 分），见 {@link SMS8700BetaAutoQCCommandAttribute}。仪器时间与自动质控结果
 * 走周期轮询（数采侧实时可见 {@code auto_qc_time} 与最近一次质控系数）。
 * </p>
 * <p>
 * 支持多固件版本：通过设备配置 firmware_version 指定，未配置时使用默认版本 V251110。
 * 版本与参数：V251110 为 29 状态/58 设置；V2.1 为 26 状态/34 设置。
 * 版本仅决定最少段数门槛，扩展参数按实际返回段数解析（版本配置偏差不丢已返回参数）。
 * </p>
 *
 * @author coffee
 * @version 1.0
 */
public class SMS8700BetaDevice extends SerialDeviceBase {

    /** 本机型型号标识，与 SaimosenIntegration CLASS_MODEL_MAP / MODEL_PROTOCOL_MAP 注册项同值。 */
    public static final String MODEL = "SMS8700Beta";

    /** 协议版本：由设备配置 firmware_version 指定，未配置则用默认版本（决定最少段数；扩展参数按实际段数解析） */
    public enum ProtocolVersion {
        /** 默认版本：仪器状态 29 参数，仪器设置 58 参数 */
        V251110(29, 58),
        /** 仪器状态 26 参数，仪器设置 34 参数（无 S4/平均温度/平均压力，无参数 35~58） */
        V2_1(26, 34);

        private final int statusParamCount;
        private final int settingsParamCount;

        ProtocolVersion(int statusParamCount, int settingsParamCount) {
            this.statusParamCount = statusParamCount;
            this.settingsParamCount = settingsParamCount;
        }

        public int getStatusParamCount() {
            return statusParamCount;
        }

        public int getSettingsParamCount() {
            return settingsParamCount;
        }

        /** 仪器状态响应最少段数：[站点,类型] + statusParamCount */
        public int getStatusMinParts() {
            return 2 + statusParamCount;
        }

        /** 从配置字符串解析，支持 "V251110"、"V2.1" 等；未知或空则返回默认版本 */
        public static ProtocolVersion fromConfig(String value) {
            if (value == null || value.trim().isEmpty()) {
                return V251110;
            }
            String v = value.trim();
            if ("V251110".equalsIgnoreCase(v)) {
                return V251110;
            }
            if ("V2.1".equalsIgnoreCase(v) || "V2_1".equalsIgnoreCase(v)) {
                return V2_1;
            }
            return V251110;
        }
    }

    private static final String CONFIG_FIRMWARE_VERSION = "firmware_version";
    private static final String REAL_DATA_CMD = "fpmchr$";
    private static final String STATUS_CMD = "fpmtwc$";
    private static final String SETTINGS_CMD = "fpmset$";
    private static final String ALARM_CMD = "fpmerr$";
    private static final String INSTRUMENT_TIME_CMD = "fpmdate$";
    private static final String AUTO_QC_RESULT_CMD = "fpmget$";
    private static final String INSTRUMENT_TIME_PREFIX = "fpmdate:";
    private static final String AUTO_QC_RESULT_PREFIX = "fpmup,";
    /** 仪器时间协议格式（应答）与展示格式（auto_qc_time）。 */
    private static final DateTimeFormatter INSTRUMENT_TIME_PROTOCOL_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter INSTRUMENT_TIME_DISPLAY_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /**
     * 命令间留隙（毫秒）：设备性能要求——连续读命令之间须留隙，盲发下一笔会应答错乱。
     * 作为 roundChain 段间 gap 注入 start()，留隙落在源锁临界区之外（不占持锁时长）。
     */
    private static final long COMMAND_GAP_MS = 300L;

    /** 轮询周期（毫秒）。生产默认=标准采集频率 5s（可经顶层键 poll_interval_sec 配置），load() 覆写。 */
    protected long pollIntervalMs = SmsDeviceBase.DEFAULT_POLL_INTERVAL_SEC * 1000L;

    /**
     * 整轮命令结局聚合：roundChain 段间无值传递，各段把自身结局并入本字段、末段读出为
     * 轮结局——版本失配设备每轮 realData/alarm 可解析而 status/settings 判不可用，
     * 整轮 false 驱动 SDK 断连态转移，聚合语义必须保真。轮次 fixedDelay 串行不重入、
     * 段间写读经 CF 完成链 happens-before，普通字段即可；段一每轮先覆写，无跨轮残留。
     */
    private boolean roundCommandOutcome;

    /** 当前设备使用的协议版本：有配置则按配置，否则默认 V251110 */
    private ProtocolVersion protocolVersion;

    private ByteResponseHandlerStrategy<byte[]> responseHandlerStrategy;

    // SMS8700Beta 报警类型映射（9 种报警类型）
    private static final Map<Integer, String> ALARM_TYPES = new HashMap<Integer, String>() {{
        put(0, "流量低报警");        // 警9
        put(1, "流量高报警");        // 警8
        put(2, "计数高报警");        // 警7
        put(3, "计数低报警");        // 警6
        put(4, "走纸超时报警");      // 警5
        put(5, "走纸报警");          // 警4
        put(6, "平台光耦失效报警");   // 警3
        put(7, "平台电机故障报警");   // 警2
        put(8, "流量校准错误报警");  // 警1
    }};

    public SMS8700BetaDevice(ConfigEntry entry) {
        super(entry);
    }

    @Override
    public String getTypeName() {
        return "sms8700betadevice";
    }

    @Override
    public void load(EcatCore core) {
        super.load(core);
        // 采集间隔（顶层键 poll_interval_sec，秒）：缺省/非法（非数字、<0.01、>60，与表单
        // range(0.01,60) 一致）一律回退 DEFAULT_POLL_INTERVAL_SEC；解析与秒→ms 换算复用
        // SmsDeviceBase.resolvePollIntervalMs（全仓只此一份）
        pollIntervalMs = SmsDeviceBase.resolvePollIntervalMs(config, SmsDeviceBase.DEFAULT_POLL_INTERVAL_SEC);
    }

    @Override
    public void init() {
        super.init();
        // 有配置 firmware_version 则按版本分支解析，否则走默认版本（单版本设备无需配置）
        Object versionObj = config.get(CONFIG_FIRMWARE_VERSION);
        this.protocolVersion = versionObj != null
                ? ProtocolVersion.fromConfig(versionObj.toString())
                : ProtocolVersion.V251110;
        log.info("SMS8700BetaDevice {} protocol version: {} (status params: {}, settings params: {})",
                getId(), protocolVersion, protocolVersion.getStatusParamCount(), protocolVersion.getSettingsParamCount());

        this.responseHandlerStrategy = new ByteResponseHandlerStrategy<>(
                serialSource,
                this::processResponse,
                this::checkByteResponse,
                this::handleException
        );
        createAttributes();
    }

    @Override
    public void start() {
        // 周期轮询（pollIntervalMs，生产默认 5s）：调度注册/源锁/锁忙跳过/异常韧性/统一日志全部由
        // SerialPolling SDK 托管。六命令各自独立源锁事务：命令间 300ms 留隙在源锁临界区之外，
        // 不占持锁时长，写者可在留隙窗内取锁（与写者 FIFO 同队）。
        // 单段解析拒绝只记 WARN，不阻断后续命令（六段照发）；轮结局 = 命令结果聚合
        // （经 roundCommandOutcome，见字段注释），轮失败的可见性由解析拒绝 WARN（too-short 首报）
        // + SDK 断连状态转移行（首败 WARN/恢复 INFO 去重）承载；段体异常中止后续段。
        SerialPolling.on(this, serialSource)
                .roundChain()
                .held(this::readRealData)
                .gap(COMMAND_GAP_MS)
                .held(this::readStatusData)
                .gap(COMMAND_GAP_MS)
                .held(this::readSettingsData)
                .gap(COMMAND_GAP_MS)
                .held(this::readAlarmData)
                .gap(COMMAND_GAP_MS)
                .held(this::readInstrumentTime)
                .gap(COMMAND_GAP_MS)
                .held(this::readAutoQcResult)
                .end()
                .every(pollIntervalMs, TimeUnit.MILLISECONDS)
                .start();
    }

    /**
     * SMS8700Beta 协议完整帧以 {@code $\r\n} 结尾。
     */
    @Override
    protected byte[] checkByteResponse(byte[] buffer) {
        if (buffer != null && buffer.length >= 3
                && buffer[buffer.length - 3] == '$'
                && buffer[buffer.length - 2] == '\r'
                && buffer[buffer.length - 1] == '\n') {
            return buffer;
        }
        return null;
    }

    private void createAttributes() {
        // 核心PM浓度属性（支持PM10, PM2.5, PM1.0）
        setAttribute(new AQAttribute("pm", AttributeClass.PM10, AirMassUnit.UGM3, AirMassUnit.UGM3, 2, true, false, null));
        setAttribute(new NumericAttribute("pm_standard", AttributeClass.PM10, AirMassUnit.UGM3, AirMassUnit.UGM3, 2, true, false));
        setAttribute(new NumericAttribute("pm_actual", AttributeClass.PM10, AirMassUnit.UGM3, AirMassUnit.UGM3, 2, true, false));

        // 仪器状态属性（29个状态参数，使用小写下划线格式）
        setAttribute(new NumericAttribute("realtime_signal", AttributeClass.PM10, AirMassUnit.UGM3, AirMassUnit.UGM3, 1, true, false));
        setAttribute(new NumericAttribute("power_supply", AttributeClass.VOLTAGE, VoltageUnit.MILLIVOLT, VoltageUnit.MILLIVOLT, 1, true, false));
        setAttribute(new NumericAttribute("ambient_pressure", AttributeClass.PRESSURE, PressureUnit.KPA, PressureUnit.KPA, 1, true, false));
        setAttribute(new NumericAttribute("standard_flow", AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, LiterFlowUnit.L_PER_MINUTE, 2, true, false));
        setAttribute(new NumericAttribute("sampling_pipe_temp", AttributeClass.INTERNAL_T, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("chassis_temp", AttributeClass.INTERNAL_T, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("detector_temp", AttributeClass.INTERNAL_T, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("environment_temp", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("sample_gas_humidity", AttributeClass.HUMIDITY, RatioUnit.PERCENT, RatioUnit.PERCENT, 1, true, false));
        setAttribute(new NumericAttribute("working_flow", AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, LiterFlowUnit.L_PER_MINUTE, 2, true, false));
        setAttribute(new NumericAttribute("sample_gas_temp", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new TextAttribute("working_status", AttributeClass.STATUS, null, null, false));
        // manual_status：用户可手动设置的状态（19个，包含所有人工可设置的状态）
        java.util.List<String> manualStatusOptions = Arrays.asList(
            AttributeStatus.NORMAL.getName(),           // 数据有效
            AttributeStatus.ALARM.getName(),            // 传感器报警
            AttributeStatus.MAINTENANCE.getName(),      // 维护
            AttributeStatus.MALFUNCTION.getName(),      // 运行不良
            AttributeStatus.CALIBRATION.getName(),      // 校准 (质控)
            AttributeStatus.ZERO_CHECK.getName(),       // 零点检查
            AttributeStatus.SPAN_CHECK.getName(),       // 跨度检查
            AttributeStatus.ACCURACY_CHECK.getName(),   // 准确度检查
            AttributeStatus.ZERO_CALIBRATION.getName(), // 零点校准
            AttributeStatus.SPAN_CALIBRATION.getName(), // 跨度校准
            AttributeStatus.FLOW_CHECK.getName(),       // 流量检查
            AttributeStatus.QUALITY_CHECK.getName(),    // 质量检查（仪器或人工设置）
            AttributeStatus.ZERO_DRIFT.getName(),       // 检定零点漂移
            AttributeStatus.SPAN_DRIFT.getName(),       // 检定跨度漂移
            AttributeStatus.SPAN_REPRODUCIBILITY.getName(), // 检定跨度重现性
            AttributeStatus.MULTI_POINT_SPAN.getName(), // 检定多点跨度(线性)
            AttributeStatus.PRECISION_CHECK.getName(),  // 精密度检查
            AttributeStatus.TEMP_PRESSURE_CALIBRATION.getName(), // 温度压力校准
            AttributeStatus.DEVICE_REPLACEMENT.getName() // 维修更换设备
        );
        setAttribute(new StringSelectAttribute("manual_status", AttributeClass.STATUS, true, manualStatusOptions));
        // manual_status / pm_status 不在 init 设臆造默认 NORMAL（setAttribute 已让 device 附着，updateValue 会构建
        // midState → markReady flush 发布 "Normal" 假样本 = false-sample）。留 null state：pm_status 经首轮轮询
        // updatePMAttribute（determineDataStatus 算真实态后 updateValue 写入）覆盖；manual_status 由操作员手动打标，
        // determineDataStatus（SerialDeviceBase）getState() null 安全读（null 即不覆盖设备解析态，与不设时同效）。

        // pm_status：所有可能的状态（20个，包括自动触发的状态）
        java.util.List<String> pmStatusOptions = Arrays.asList(
            AttributeStatus.NORMAL.getName(),
            AttributeStatus.ALARM.getName(),
            AttributeStatus.CALIBRATION.getName(),
            AttributeStatus.QUALITY_CHECK.getName(),
            AttributeStatus.WAITING.getName(),
            AttributeStatus.MAINTENANCE.getName(),
            AttributeStatus.MALFUNCTION.getName(),
            AttributeStatus.ZERO_CHECK.getName(),
            AttributeStatus.SPAN_CHECK.getName(),
            AttributeStatus.ACCURACY_CHECK.getName(),
            AttributeStatus.ZERO_CALIBRATION.getName(),
            AttributeStatus.SPAN_CALIBRATION.getName(),
            AttributeStatus.FLOW_CHECK.getName(),
            AttributeStatus.ZERO_DRIFT.getName(),
            AttributeStatus.SPAN_DRIFT.getName(),
            AttributeStatus.SPAN_REPRODUCIBILITY.getName(),
            AttributeStatus.MULTI_POINT_SPAN.getName(),
            AttributeStatus.PRECISION_CHECK.getName(),
            AttributeStatus.TEMP_PRESSURE_CALIBRATION.getName(),
            AttributeStatus.DEVICE_REPLACEMENT.getName()
        );
        setAttribute(new StringSelectAttribute("pm_status", AttributeClass.STATUS, false, pmStatusOptions));
        // pm_status 亦不在 init 臆造默认（见上方 manual_status 注释同因）；首轮轮询写真实态。
        setAttribute(new NumericAttribute("blank_count_rate", AttributeClass.FREQUENCY, FrequencyUnit.HERTZ, FrequencyUnit.HERTZ, 0, true, false));
        setAttribute(new NumericAttribute("measure_count_rate", AttributeClass.FREQUENCY, FrequencyUnit.HERTZ, FrequencyUnit.HERTZ, 0, true, false));
        setAttribute(new NumericAttribute("spot_remaining", AttributeClass.VALUE, null, null, 0, true, false));
        setAttribute(new TextAttribute("error_code", AttributeClass.STATUS, null, null, false));
        setAttribute(new NumericAttribute("flow_total", AttributeClass.VALUE, null, null, 1, true, false));
        setAttribute(new NumericAttribute("s4_parameter", AttributeClass.STATUS, null, null, 0, true, false));
        setAttribute(new NumericAttribute("average_temp", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("average_pressure", AttributeClass.PRESSURE, PressureUnit.KPA, PressureUnit.KPA, 1, true, false));

        // 仪器设置参数（58个参数，使用小写下划线格式）
        setAttribute(new NumericAttribute("env_pressure_intercept", AttributeClass.PRESSURE, PressureUnit.KPA, PressureUnit.KPA, 3, true, false));
        setAttribute(new NumericAttribute("env_pressure_slope", AttributeClass.PRESSURE, null, null, 5, true, false));
        setAttribute(new NumericAttribute("env_temp_intercept", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 3, true, false));
        setAttribute(new NumericAttribute("env_temp_slope", AttributeClass.TEMPERATURE, null, null, 5, true, false));
        setAttribute(new NumericAttribute("concentration_intercept", AttributeClass.PM10, AirMassUnit.UGM3, AirMassUnit.UGM3, 3, true, false));
        setAttribute(new NumericAttribute("realtime_concentration_sd_setting", AttributeClass.PERCENTAGE, null, null, 0, true, false));
        setAttribute(new NumericAttribute("sampling_time", AttributeClass.TIME, TimeDeltaUnit.MINUTE, TimeDeltaUnit.MINUTE, 1, true, false));
        setAttribute(new NumericAttribute("flow_intercept", AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, LiterFlowUnit.L_PER_MINUTE, 3, true, false));
        setAttribute(new NumericAttribute("flow_slope", AttributeClass.FLOW, null, null, 5, true, false));
        setAttribute(new NumericAttribute("humidity_intercept", AttributeClass.HUMIDITY, RatioUnit.PERCENT, RatioUnit.PERCENT, 3, true, false));
        setAttribute(new NumericAttribute("humidity_slope", AttributeClass.HUMIDITY, null, null, 5, true, false));
        setAttribute(new NumericAttribute("humidity_setpoint", AttributeClass.HUMIDITY, RatioUnit.PERCENT, RatioUnit.PERCENT, 1, true, false));
        setAttribute(new NumericAttribute("concentration_slope", AttributeClass.PM10, null, null, 5, true, false));
        setAttribute(new NumericAttribute("countrate_sd_setting", AttributeClass.PERCENTAGE, null, null, 0, true, false));
        setAttribute(new NumericAttribute("standard_film_mass", AttributeClass.PM10, WeightUnit.UG, WeightUnit.UG, 1, true, false));
        setAttribute(new TextAttribute("work_mode", AttributeClass.STATUS, null, null, false));
        setAttribute(new NumericAttribute("counting_time", AttributeClass.TIME, TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 0, true, false));
        setAttribute(new NumericAttribute("flow_lower_limit", AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, LiterFlowUnit.L_PER_MINUTE, 2, true, false));
        setAttribute(new NumericAttribute("flow_setting", AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, LiterFlowUnit.L_PER_MINUTE, 2, true, false));
        setAttribute(new NumericAttribute("spot_quantity", AttributeClass.VALUE, null, null, 0, true, false));
        setAttribute(new NumericAttribute("temp_setpoint", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 1, true, false));
        setAttribute(new NumericAttribute("calibration_film_coefficient", AttributeClass.PM10, null, null, 5, true, false));
        setAttribute(new NumericAttribute("sample_gas_temp_slope", AttributeClass.TEMPERATURE, null, null, 5, true, false));
        setAttribute(new NumericAttribute("sample_gas_temp_intercept", AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, TemperatureUnit.CELSIUS, 3, true, false));
        setAttribute(new TextAttribute("device_brand", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("device_model", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("software_version", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("zero_point", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("sampling_spot_selection", AttributeClass.STATUS, null, null, false));
        setAttribute(new NumericAttribute("low_concentration_threshold", AttributeClass.PM10, null, null, 0, true, false));
        setAttribute(new NumericAttribute("platform_runtime", AttributeClass.TIME, TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 0, true, false));
        setAttribute(new NumericAttribute("flow_adjust_time", AttributeClass.TIME, TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 1, true, false));
        setAttribute(new NumericAttribute("sampling_delay", AttributeClass.TIME, TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 1, true, false));
        setAttribute(new NumericAttribute("cleaning_time_setting", AttributeClass.TIME, TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 0, true, false));
        setAttribute(new TextAttribute("interface_display", AttributeClass.STATUS, null, null, false));
        setAttribute(new TextAttribute("use_concentration", AttributeClass.STATUS, null, null, false));
        setAttribute(new TextAttribute("humidity_collection", AttributeClass.STATUS, null, null, false));
        setAttribute(new TextAttribute("acquisition_board_version", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("pressure_chip_selection", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("concentration_unit", AttributeClass.TEXT, null, null, false));
        setAttribute(new TextAttribute("instrument_alarm_enabled", AttributeClass.STATUS, null, null, false));
        setAttribute(new TextAttribute("cleaning_enabled", AttributeClass.STATUS, null, null, false));
        setAttribute(new TextAttribute("filter_quantity", AttributeClass.TEXT, null, null, false));

        // 报警属性
        setAttribute(new BinaryAttribute("general_alarm", AttributeClass.GENERAL_ALARM, false));
        setAttribute(new TextAttribute("alarm_info", AttributeClass.TEXT, null, null, false));

        // 自动质控：下发命令属性（fpmaut$）+ 轮询应答数据属性（fpmdate/fpmget 由周期轮询更新）
        setAttribute(new SMS8700BetaAutoQCCommandAttribute("auto_qc_command",
                AttributeClass.DISPATCH_COMMAND, serialSource));
        setAttribute(new TextAttribute("auto_qc_time", AttributeClass.TEXT, null, null, false));
        setAttribute(new NumericAttribute("auto_qc_standard_mass", AttributeClass.PM10,
                WeightUnit.UG, WeightUnit.UG, 1, true, false));
        setAttribute(new NumericAttribute("auto_qc_mass", AttributeClass.PM10,
                WeightUnit.UG, WeightUnit.UG, 1, true, false));
        setAttribute(new NumericAttribute("auto_qc_orig_film_coefficient", AttributeClass.VALUE,
                null, null, 4, true, false));
        setAttribute(new NumericAttribute("auto_qc_film_coefficient", AttributeClass.VALUE,
                null, null, 4, true, false));
        setAttribute(new NumericAttribute("auto_qc_calibration_error", AttributeClass.VALUE,
                null, null, 2, true, false));
    }

    /**
     * 仪器时间应答（fpmdate，轮询）：协议 YYYYmmddHHMMSS → auto_qc_time 展示为 yyyy-MM-dd HH:mm:ss。
     */
    private void updateAutoQcInstrumentTime(String instrumentTime) {
        AttributeBase<?> attr = getAttrs().get("auto_qc_time");
        if (attr instanceof TextAttribute) {
            ((TextAttribute) attr).updateValue(formatInstrumentTime(instrumentTime), AttributeStatus.NORMAL);
        }
        publicAttrsState();
    }

    private static String formatInstrumentTime(String instrumentTime) {
        try {
            return LocalDateTime.parse(instrumentTime, INSTRUMENT_TIME_PROTOCOL_FORMAT)
                    .format(INSTRUMENT_TIME_DISPLAY_FORMAT);
        } catch (DateTimeParseException e) {
            return instrumentTime;
        }
    }

    /** 自动质控结果：更新 MASS 标准值、MASS 计算值、原/新 Mass 系数与校准误差。 */
    private void updateAutoQcResult(double standardMass, double mass,
                                    double originalCoefficient, double newCoefficient,
                                    double calibrationError) {
        updateAutoQcNumericAttribute("auto_qc_standard_mass", standardMass);
        updateAutoQcNumericAttribute("auto_qc_mass", mass);
        updateAutoQcNumericAttribute("auto_qc_orig_film_coefficient", originalCoefficient);
        updateAutoQcNumericAttribute("auto_qc_film_coefficient", newCoefficient);
        updateAutoQcNumericAttribute("auto_qc_calibration_error", calibrationError);
        publicAttrsState();
    }

    private void updateAutoQcNumericAttribute(String attrId, double value) {
        AttributeBase<?> attr = getAttrs().get(attrId);
        if (attr instanceof NumericAttribute) {
            ((NumericAttribute) attr).updateValue(value, AttributeStatus.NORMAL);
        }
    }

    /**
     * 段一（实时浓度读，独立源锁事务）：fpmchr$ 问询。结局并入 {@link #roundCommandOutcome}
     * （每轮覆写起算）；段体恒回 true——单段解析拒绝仅记 WARN，不阻断后续命令；
     * 段体异常仍中止后续段。
     */
    CompletableFuture<Boolean> readRealData(SerialSource source) {
        return sendCommand(REAL_DATA_CMD.getBytes()).thenApply(ok -> {
            roundCommandOutcome = ok;
            return true;
        });
    }

    /** 段二（仪器状态读，独立源锁事务）：fpmtwc$ 问询。结局并入聚合，段体恒回 true（无 false 门）。 */
    CompletableFuture<Boolean> readStatusData(SerialSource source) {
        return sendCommand(STATUS_CMD.getBytes()).thenApply(ok -> {
            roundCommandOutcome &= ok;
            return true;
        });
    }

    /** 段三（设置参数读，独立源锁事务）：fpmset$ 问询。结局并入聚合，段体恒回 true（无 false 门）。 */
    CompletableFuture<Boolean> readSettingsData(SerialSource source) {
        return sendCommand(SETTINGS_CMD.getBytes()).thenApply(ok -> {
            roundCommandOutcome &= ok;
            return true;
        });
    }

    /**
     * 段四（报警读，独立源锁事务）：fpmerr$ 问询。结局并入聚合，段体恒回 true（无 false 门）。
     */
    CompletableFuture<Boolean> readAlarmData(SerialSource source) {
        return sendCommand(ALARM_CMD.getBytes()).thenApply(ok -> {
            roundCommandOutcome &= ok;
            return true;
        });
    }

    /** 段五（仪器时间读，独立源锁事务）：fpmdate$ 问询。结局并入聚合，段体恒回 true（无 false 门）。 */
    CompletableFuture<Boolean> readInstrumentTime(SerialSource source) {
        return sendCommand(INSTRUMENT_TIME_CMD.getBytes()).thenApply(ok -> {
            roundCommandOutcome &= ok;
            return true;
        });
    }

    /**
     * 段六（自动质控结果读，独立源锁事务）：fpmget$ 问询。末段——轮结局=全命令结局聚合。
     */
    CompletableFuture<Boolean> readAutoQcResult(SerialSource source) {
        return sendCommand(AUTO_QC_RESULT_CMD.getBytes()).thenApply(ok -> roundCommandOutcome && ok);
    }

    private CompletableFuture<Boolean> sendCommand(byte[] cmd) {
        return serialSource.asyncSendData(cmd)
               .thenCompose(v -> responseHandlerStrategy.handleResponse(new ByteResponseHandlingContext<>(cmd)));
    }

    private Boolean processResponse(ByteResponseHandlingContext<byte[]> context) {
        String result = context.getReceiveBuffer().toString();
        if (result.endsWith("$\r\n")) {
            result = result.replace("\r\n", "");
            String sentCmd = new String(context.getNewValue());
            if (sentCmd.equals(REAL_DATA_CMD)) {
                // 处理实时浓度响应（PM=, *PM=, %PM=, !PM=, #PM=）
                if (result.matches("^[*%!#]?PM=.*\\$")) {
                    updatePMAttribute(result);
                    return true;
                }
            } else if (sentCmd.equals(STATUS_CMD)) {
                // 处理仪器状态响应（[站点地址,颗粒物类型,状态1...状态27$]）
                // 返回解析结果：too-short 拒绝 = 本命令事务失败（有响应但数据不可用）
                return parseStatusResponse(result);
            } else if (sentCmd.equals(SETTINGS_CMD)) {
                // 处理设置参数响应（fpmset=参数1...参数58$）
                if (result.startsWith("fpmset=")) {
                    return parseSettingsResponse(result);
                }
            } else if (sentCmd.equals(ALARM_CMD)) {
                // 处理报警响应（PMERROR:警9,警8,...,警1$）
                parseAlarmResponse(result);
                return true;
            } else if (sentCmd.equals(INSTRUMENT_TIME_CMD)) {
                // 处理仪器时间响应（fpmdate:YYYYmmddHHMMSS,crc$）
                return parseInstrumentTimeResponse(result);
            } else if (sentCmd.equals(AUTO_QC_RESULT_CMD)) {
                // 处理自动质控结果响应（fpmup,S,MASS标准值,MASS计算值,原Mass系数,新Mass系数,校准误差,crc$）
                return parseAutoQcResultResponse(result);
            }
        }
        log.warn("Unprocessed response: " + result);
        return false;
    }

    /**
     * 浓度字段：数值 + 可选单位。单位按 μg/m³ / mg/m³ 归一（容忍 µ/μ、大小写、上标 ³ 与空白），
     * 无单位按 μg/m³ 处理；mg/m³ 换算 ×1000。其它单位拒绝并 WARN（带原始帧，避免静默丢数）。
     */
    private static final Pattern CONCENTRATION_FIELD_PATTERN =
            Pattern.compile("^(-?\\d+(?:\\.\\d+)?)\\s*([^\\s]*)$");

    /**
     * 解析单个浓度字段：'---'（含 '---ug/m3' 占位形态）/空 = 无效占位返回 null；
     * 无法识别数值/单位时 WARN 并返回 null。
     */
    private Double parseConcentrationField(String field, String rawFrame) {
        String trimmed = field.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("---")) {
            return null;
        }
        Matcher matcher = CONCENTRATION_FIELD_PATTERN.matcher(trimmed);
        if (!matcher.matches()) {
            log.warn("Unrecognized concentration field '" + trimmed + "' in frame: " + rawFrame);
            return null;
        }
        double value = Double.parseDouble(matcher.group(1));
        String unit = matcher.group(2).toLowerCase(Locale.ROOT)
                .replace('µ', 'u').replace('μ', 'u').replace('³', '3');
        if (unit.isEmpty() || "ug/m3".equals(unit)) {
            return value;
        }
        if ("mg/m3".equals(unit)) {
            return value * 1000.0;
        }
        log.warn("Unsupported concentration unit '" + matcher.group(2) + "' in frame: " + rawFrame);
        return null;
    }

    private void updatePMAttribute(String valueStr) {
        try {
            log.debug("PM frame: " + valueStr);
            // 使用基类方法确定最终状态（优先级：手动状态 > 报警状态 > 数据前缀状态）
            AttributeStatus status = determineDataStatus(valueStr, "manual_status", "general_alarm");

            // 提取前缀和数值部分
            String numericPart = valueStr;
            if (valueStr.startsWith("*") || valueStr.startsWith("#") || valueStr.startsWith("%") || valueStr.startsWith("!")) {
                numericPart = valueStr.substring(1);
            }

            // 更新设备状态
            deviceStatus = mapAttributeStatusToDeviceStatus(status);

            // 解析PM值：PM=[标况浓度],[实际浓度][单位]$
            String pmData = numericPart.replaceFirst("[*%!#]?PM=", "").replace("$", "");
            String[] pmParts = pmData.split(",");

            if (pmParts.length < 2) {
                log.warn("PM frame fields too few (need standard,actual): " + valueStr);
                publicAttrsState();
                return;
            }

            // 更新标况浓度（协议无单位，容忍带单位形态）
            Double standardValue = parseConcentrationField(pmParts[0], valueStr);
            if (standardValue != null) {
                updateAttribute("pm_standard", AttributeType.NUMERIC, standardValue, status);
            }

            // 更新实际浓度：ADM 实时浓度（pm）与 pm_actual 均由该字段驱动
            Double actualValue = parseConcentrationField(pmParts[1], valueStr);
            if (actualValue != null) {
                updateAttribute("pm_actual", AttributeType.NUMERIC, String.valueOf(actualValue), status);

                // 更新主要AQI属性
                AQAttribute pmAttr = (AQAttribute) getAttrs().get("pm");
                if (pmAttr != null) {
                    pmAttr.updateValue(actualValue, status);
                }

                // 更新pm_status只读属性（显示最终状态）
                AttributeBase<?> pmStatusAttr = getAttrs().get("pm_status");
                if (pmStatusAttr != null && pmStatusAttr instanceof StringSelectAttribute) {
                    StringSelectAttribute statusAttr = (StringSelectAttribute) pmStatusAttr;
                    statusAttr.updateValue(status.getName());
                }
            }

            publicAttrsState();
        } catch (Exception e) {
            log.error("PM value parse error: " + valueStr, e);
        }
    }

    /**
     * 仪器状态解析：firmware_version 决定最少段数（V2.1=28 / 默认=31）；
     * 扩展三项（S4、平均温度、平均压力）按实际返回段数（≥31）解析。
     * V2.1 格式：[设备编号],[颗粒物类型],[状态1]...[状态26]$，无外层方括号时直接按逗号拆分。
     *
     * @return true = 解析并更新属性；false = 响应不可用（too-short 拒绝，保留 WARN 首报信号，
     *         版本失配时整轮判 false，SDK 断连状态转移行据此先报 DOWN）
     */
    private boolean parseStatusResponse(String result) {
        try {
            String content = result.endsWith("$") ? result.substring(0, result.length() - 1) : result;
            if (content.startsWith("[") && content.endsWith("]")) {
                content = content.substring(1, content.length() - 1);
            }
            String[] statusParts = content.split(",");
            int minParts = protocolVersion.getStatusMinParts();
            if (statusParts.length < minParts) {
                log.warn("Status response too short: version {} needs at least {} parts, got {}",
                        protocolVersion, minParts, statusParts.length);
                return false;
            }

            // 使用 this.deviceStatus（由 updatePMAttribute 中 determineDataStatus 设置），
            // 而非 getDeviceStatus()（会触发 computeDeviceStatus 导致循环依赖）
            AttributeStatus status = mapDeviceStatusToAttributeStatus(this.deviceStatus);

            // V2.1 协议：[0]设备编号 [1]颗粒物类型 [2]状态1 实时信号 ...[27]状态26 流量和
            // 状态序号与数组索引：状态1->[2], 状态3->[4], 状态4->[5], ..., 状态10->[11], ..., 状态26->[27]
            updateAttribute("realtime_signal", AttributeType.NUMERIC, statusParts[2], status);
            updateAttribute("power_supply", AttributeType.NUMERIC, statusParts[4], status);
            updateAttribute("ambient_pressure", AttributeType.NUMERIC, statusParts[5], status);
            updateAttribute("standard_flow", AttributeType.NUMERIC, statusParts[6], status);
            updateAttribute("sampling_pipe_temp", AttributeType.NUMERIC, statusParts[7], status);
            updateAttribute("chassis_temp", AttributeType.NUMERIC, statusParts[8], status);
            updateAttribute("detector_temp", AttributeType.NUMERIC, statusParts[11], status);
            updateAttribute("environment_temp", AttributeType.NUMERIC, statusParts[12], status);
            updateAttribute("sample_gas_humidity", AttributeType.NUMERIC, statusParts[13], status);
            updateAttribute("working_flow", AttributeType.NUMERIC, statusParts[14], status);
            updateAttribute("sample_gas_temp", AttributeType.NUMERIC, statusParts[15], status);
            updateAttribute("working_status", AttributeType.TEXT, statusParts[16], status);
            updateAttribute("blank_count_rate", AttributeType.NUMERIC, statusParts[17], status);
            updateAttribute("measure_count_rate", AttributeType.NUMERIC, statusParts[18], status);
            updateAttribute("spot_remaining", AttributeType.NUMERIC, statusParts[21], status);
            updateAttribute("error_code", AttributeType.TEXT, statusParts[22], status);
            updateAttribute("flow_total", AttributeType.NUMERIC, statusParts[27], status);

            // 扩展状态（S4、平均温度、平均压力）按实际返回段数解析：不依赖 firmware_version 配置，
            // 版本误配不丢已返回的参数（V1.2 实况 36 段：2+29 状态+3 扩展+空字段等）
            if (statusParts.length >= 31) {
                updateAttribute("s4_parameter", AttributeType.NUMERIC, statusParts[28], status);
                updateAttribute("average_temp", AttributeType.NUMERIC, statusParts[29], status);
                updateAttribute("average_pressure", AttributeType.NUMERIC, statusParts[30], status);
            }

            publicAttrsState();
            return true;
        } catch (Exception e) {
            log.error("Error parsing status response: " + result, e);
            return false;
        }
    }

    /**
     * 仪器设置解析：firmware_version 决定最少段数（V2.1=31 / 默认=58）；
     * 品牌/型号/版本（≥34 段）与扩展参数 35~50（≥50 段）按实际返回段数解析，
     * 版本配置偏差不影响已返回参数的展示。V2.1 实际设备可能返回 31 个参数（无品牌/型号/版本）。
     *
     * @return true = 解析并更新属性；false = 响应不可用（too-short 拒绝，语义同 {@link #parseStatusResponse}）
     */
    private boolean parseSettingsResponse(String result) {
        try {
            String content = result.replace("fpmset=", "").trim();
            if (content.endsWith("$")) {
                content = content.substring(0, content.length() - 1);
            }
            String[] settingsParts = content.split(" ");
            int minParams = protocolVersion == ProtocolVersion.V2_1 ? 31 : protocolVersion.getSettingsParamCount();
            if (settingsParts.length < minParams) {
                log.warn("Settings response too short: version {} needs at least {} parts, got {}",
                        protocolVersion, minParams, settingsParts.length);
                return false;
            }

            // 使用 this.deviceStatus（由 updatePMAttribute 中 determineDataStatus 设置），
            // 而非 getDeviceStatus()（会触发 computeDeviceStatus 导致循环依赖）
            AttributeStatus status = mapDeviceStatusToAttributeStatus(this.deviceStatus);

            // 公共部分：参数 1~30（索引 0~29）两种版本均有；31~34 需 length>=34
            updateAttribute("env_pressure_intercept", AttributeType.NUMERIC, settingsParts[0], status);
            updateAttribute("env_pressure_slope", AttributeType.NUMERIC, settingsParts[1], status);
            updateAttribute("env_temp_intercept", AttributeType.NUMERIC, settingsParts[2], status);
            updateAttribute("env_temp_slope", AttributeType.NUMERIC, settingsParts[3], status);
            updateAttribute("concentration_intercept", AttributeType.NUMERIC, settingsParts[5], status);
            updateAttribute("realtime_concentration_sd_setting", AttributeType.NUMERIC, settingsParts[6], status);
            updateAttribute("sampling_time", AttributeType.NUMERIC, settingsParts[7], status);
            updateAttribute("flow_intercept", AttributeType.NUMERIC, settingsParts[8], status);
            updateAttribute("flow_slope", AttributeType.NUMERIC, settingsParts[9], status);
            updateAttribute("countrate_sd_setting", AttributeType.NUMERIC, settingsParts[10], status);
            updateAttribute("humidity_intercept", AttributeType.NUMERIC, settingsParts[11], status);
            updateAttribute("humidity_slope", AttributeType.NUMERIC, settingsParts[12], status);
            updateAttribute("humidity_setpoint", AttributeType.NUMERIC, settingsParts[13], status);
            updateAttribute("concentration_slope", AttributeType.NUMERIC, settingsParts[14], status);
            updateAttribute("standard_film_mass", AttributeType.NUMERIC, settingsParts[15], status);
            updateAttribute("work_mode", AttributeType.TEXT, settingsParts[16], status);
            updateAttribute("counting_time", AttributeType.NUMERIC, settingsParts[17], status);
            updateAttribute("flow_lower_limit", AttributeType.NUMERIC, settingsParts[18], status);
            updateAttribute("flow_setting", AttributeType.NUMERIC, settingsParts[19], status);
            updateAttribute("spot_quantity", AttributeType.NUMERIC, settingsParts[20], status);
            updateAttribute("temp_setpoint", AttributeType.NUMERIC, settingsParts[22], status);
            // 参数30/31 样气温度斜率/截距（索引29/30），需 length>=31
            updateAttribute("sample_gas_temp_slope", AttributeType.NUMERIC, settingsParts[29], status);
            updateAttribute("sample_gas_temp_intercept", AttributeType.NUMERIC, settingsParts[30], status);
            // 参数32/33/34 设备品牌/型号/软件版本，仅当 length>=34 时解析（部分 V2.1 设备仅返回 31 个参数）
            if (settingsParts.length >= 34) {
                updateAttribute("device_brand", AttributeType.TEXT, settingsParts[31], status);
                updateAttribute("device_model", AttributeType.TEXT, settingsParts[32], status);
                updateAttribute("software_version", AttributeType.TEXT, settingsParts[33], status);
            }

            // 扩展设置参数 35~50（索引 34~49）按实际返回段数解析：不依赖 firmware_version 配置，
            // 版本误配不丢已返回的参数（V1.2 实况 58 参数 + CRC = 59 段；V2.1 31 参数时自然跳过）
            if (settingsParts.length >= 50) {
                updateAttribute("zero_point", AttributeType.TEXT, settingsParts[34], status);
                updateAttribute("sampling_spot_selection", AttributeType.TEXT, settingsParts[35], status);
                updateAttribute("low_concentration_threshold", AttributeType.NUMERIC, settingsParts[36], status);
                updateAttribute("platform_runtime", AttributeType.NUMERIC, settingsParts[37], status);
                updateAttribute("flow_adjust_time", AttributeType.NUMERIC, settingsParts[38], status);
                updateAttribute("sampling_delay", AttributeType.NUMERIC, settingsParts[39], status);
                updateAttribute("cleaning_time_setting", AttributeType.NUMERIC, settingsParts[40], status);
                updateAttribute("interface_display", AttributeType.TEXT, settingsParts[41], status);
                updateAttribute("use_concentration", AttributeType.TEXT, settingsParts[42], status);
                updateAttribute("humidity_collection", AttributeType.TEXT, settingsParts[43], status);
                updateAttribute("acquisition_board_version", AttributeType.TEXT, settingsParts[44], status);
                updateAttribute("pressure_chip_selection", AttributeType.TEXT, settingsParts[45], status);
                updateAttribute("concentration_unit", AttributeType.TEXT, settingsParts[46], status);
                updateAttribute("instrument_alarm_enabled", AttributeType.TEXT, settingsParts[47], status);
                updateAttribute("cleaning_enabled", AttributeType.TEXT, settingsParts[48], status);
                updateAttribute("filter_quantity", AttributeType.TEXT, settingsParts[49], status);
            }

            publicAttrsState();
            return true;
        } catch (Exception e) {
            log.error("Error parsing settings response: " + result, e);
            return false;
        }
    }

    /**
     * 解析报警响应数据（SMS8700Beta 有 9 种报警类型）
     */
    private void parseAlarmResponse(String result) {
        try {
            // 检查响应格式是否正确
            if (result.startsWith("PMERROR:") && result.endsWith("$")) {
                // 提取报警部分
                String alarmPart = result.substring("PMERROR:".length(), result.length() - 1);
                String[] alarmValues = alarmPart.split(",");

                // 确保至少有9个值，验证码（如BE01）会被忽略
                if (alarmValues.length >= 9) {
                    boolean hasAlarm = false;
                    StringBuilder alarmInfo = new StringBuilder();

                    // 只处理前9个报警值（索引0-8），忽略验证码
                    for (int i = 0; i < 9; i++) {
                        try {
                            int alarmCode = Integer.parseInt(alarmValues[i].trim());
                            if (alarmCode != 0) {
                                hasAlarm = true;
                                if (alarmInfo.length() > 0) {
                                    alarmInfo.append("; ");
                                }
                                // 使用Map查找报警描述
                                String alarmDescription = ALARM_TYPES.get(i);
                                if (alarmDescription != null) {
                                    alarmInfo.append(alarmDescription);
                                }
                            }
                        } catch (NumberFormatException e) {
                            log.warn("Invalid alarm value: " + alarmValues[i]);
                        }
                    }

                    // 更新报警属性 - 添加防御性编程
                    BinaryAttribute generalAlarmAttr = (BinaryAttribute) getAttrs().get("general_alarm");
                    TextAttribute alarmInfoAttr = (TextAttribute) getAttrs().get("alarm_info");

                    if (generalAlarmAttr == null) {
                        log.warn("General alarm attribute not found in device attributes");
                    } else {
                        if (hasAlarm) {
                            generalAlarmAttr.turnOn();
                        } else {
                            generalAlarmAttr.turnOff();
                        }
                    }

                    if (alarmInfoAttr == null) {
                        log.warn("Alarm info attribute not found in device attributes");
                    } else {
                        if (hasAlarm) {
                            alarmInfoAttr.updateValue(alarmInfo.toString());
                        } else {
                            alarmInfoAttr.updateValue(null);
                        }
                    }

                    publicAttrsState();
                }
            }
        } catch (Exception e) {
            log.error("Error parsing alarm response: " + result, e);
        }
    }

    /**
     * 仪器时间解析（轮询）：fpmdate:YYYYmmddHHMMSS,crc$ → auto_qc_time（展示 yyyy-MM-dd HH:mm:ss）。
     *
     * @return true = 解析并更新；false = 响应不可用（格式/时间字段非法）
     */
    private boolean parseInstrumentTimeResponse(String result) {
        String payload = result.endsWith("$") ? result.substring(0, result.length() - 1) : result;
        if (!payload.startsWith(INSTRUMENT_TIME_PREFIX)) {
            log.warn("SMS8700Beta 仪器时间应答格式错误: " + result);
            return false;
        }
        String instrumentTime = payload.substring(INSTRUMENT_TIME_PREFIX.length()).split(",")[0].trim();
        if (!instrumentTime.matches("\\d{14}")) {
            log.warn("SMS8700Beta 仪器时间应答时间字段非法（须 YYYYmmddHHMMSS）: " + result);
            return false;
        }
        updateAutoQcInstrumentTime(instrumentTime);
        return true;
    }

    /**
     * 自动质控结果解析（轮询）：fpmup,S,MASS标准值,MASS计算值,原Mass系数,新Mass系数,校准误差,crc$。
     * S=0（未下发质控）/ S=1（质控中）属合法状态：无结果、保留上次值，不判失败；
     * S=2 解析五项数值更新属性。轮询日志走 debug，避免每 5s 刷屏。
     *
     * @return true = 应答合法（含无结果的 S=0/1）；false = 格式/状态/数值非法
     */
    private boolean parseAutoQcResultResponse(String result) {
        String payload = result.endsWith("$") ? result.substring(0, result.length() - 1) : result;
        if (!payload.startsWith(AUTO_QC_RESULT_PREFIX)) {
            log.warn("SMS8700Beta 自动质控结果应答格式错误: " + result);
            return false;
        }
        String[] parts = payload.substring(AUTO_QC_RESULT_PREFIX.length()).split(",");
        int qcState;
        try {
            qcState = Integer.parseInt(parts[0].trim());
        } catch (NumberFormatException e) {
            log.warn("SMS8700Beta 自动质控结果应答质控状态非法: " + result);
            return false;
        }
        if (qcState == 0 || qcState == 1) {
            log.debug("SMS8700Beta 自动质控结果：S={}（{}），无结果，保留上次值",
                    qcState, qcState == 0 ? "未下发质控指令" : "质控中");
            return true;
        }
        if (qcState != 2) {
            log.warn("SMS8700Beta 自动质控结果应答未知质控状态 S=" + qcState + ": " + result);
            return false;
        }
        if (parts.length < 6) {
            log.warn("SMS8700Beta 自动质控结果应答字段不足: " + result);
            return false;
        }
        try {
            double standardMass = Double.parseDouble(parts[1].trim());
            double mass = Double.parseDouble(parts[2].trim());
            double originalCoefficient = Double.parseDouble(parts[3].trim());
            double newCoefficient = Double.parseDouble(parts[4].trim());
            double calibrationError = Double.parseDouble(parts[5].trim());
            updateAutoQcResult(standardMass, mass, originalCoefficient, newCoefficient, calibrationError);
            log.debug("SMS8700Beta 自动质控结果: MASS标准值={}, MASS计算值={}, 原Mass系数={}, 新Mass系数={}, 校准误差={}",
                    standardMass, mass, originalCoefficient, newCoefficient, calibrationError);
            return true;
        } catch (NumberFormatException e) {
            log.warn("SMS8700Beta 自动质控结果数值解析失败: " + result);
            return false;
        }
    }

    private void updateAttribute(String attrId, AttributeType type, String valueStr, AttributeStatus status) {
        AttributeBase<?> attr = getAttrs().get(attrId);
        if (attr == null) {
            log.warn("Attribute not found: " + attrId);
            return;
        }

        switch (type) {
            case NUMERIC:
                if (attr instanceof NumericAttribute) {
                    try {
                        // 处理协议中的"---"占位符
                        if ("---".equals(valueStr.trim())) {
                            log.debug("Received placeholder value '---' for attribute: " + attrId);
                            return;  // 占位符数据，不更新属性，保持原状态
                        }
                        double value = Double.parseDouble(valueStr);
                        ((NumericAttribute) attr).updateValue(value, status);
                    } catch (NumberFormatException e) {
                        log.debug("Value is not numeric for NumericAttribute: " + attrId + " = " + valueStr);
                        // 解析失败时不设置状态，属性保持原状态
                    }
                } else {
                    log.error("Attribute is not NumericAttribute: " + attrId);
                }
                break;

            case TEXT:
                if (attr instanceof TextAttribute) {
                    ((TextAttribute) attr).updateValue(valueStr);
                    attr.setStatus(status);
                } else {
                    log.error("Attribute is not TextAttribute: " + attrId);
                }
                break;
        }
    }

    private void updateAttribute(String attrId, AttributeType type, double value, AttributeStatus status) {
        updateAttribute(attrId, type, String.valueOf(value), status);
    }

    /**
     * DeviceStatus → AttributeStatus 反映射：状态/设置报文与实时浓度共用同一已解析状态
     * （最终状态由实时浓度段的 determineDataStatus 决定，状态/设置段沿用）。
     */
    private static AttributeStatus mapDeviceStatusToAttributeStatus(DeviceStatus ds) {
        if (ds == null) {
            return AttributeStatus.EMPTY;
        }
        switch (ds) {
            case NORMAL:
                return AttributeStatus.NORMAL;
            case ALARM:
                return AttributeStatus.ALARM;
            case CALIBRATION:
                return AttributeStatus.CALIBRATION;
            case DIAGNOSTIC:
                return AttributeStatus.QUALITY_CHECK;
            case MAINTENANCE:
            case RECOVERY:
                return AttributeStatus.MAINTENANCE;
            case WARM_UP:
                return AttributeStatus.WAITING;
            default:
                return AttributeStatus.EMPTY;
        }
    }
}
