package com.ecat.integration.SaimosenIntegration;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.core.EcatCore;
import com.ecat.core.State.AttributeAbility;
import com.ecat.core.State.AttributeClass;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.NumericAttribute;
import com.ecat.core.State.StringSelectAttribute;
import com.ecat.core.State.Unit.LiterFlowUnit;
import com.ecat.core.State.Unit.PressureUnit;
import com.ecat.core.State.Unit.RatioUnit;
import com.ecat.core.State.Unit.TemperatureUnit;
import com.ecat.core.State.Unit.TimeDeltaUnit;
import com.ecat.core.State.UnitInfo;
import com.ecat.integration.ModbusIntegration.Attribute.ModbusFloatAttribute;
import com.ecat.integration.ModbusIntegration.EndianConverter.BigEndianConverter;
import com.ecat.integration.ModbusIntegration.EndianConverter.EndianConverter;
import com.ecat.integration.ModbusIntegration.ModbusSource;
import com.ecat.integration.ModbusIntegration.ModbusTransactionStrategy;
import com.ecat.integration.ModbusIntegration.Sdk.ModbusPolling;
import com.ecat.integration.ModbusIntegration.Sdk.ModbusSdkTimers;
import com.serotonin.modbus4j.msg.ReadHoldingRegistersResponse;

/**
 * 赛默森 SMS8220V2 颗粒物零点流量自动质控仪（实现类 SMS8220V2Device，颗粒物流量零点质控程序 · Modbus RTU V2.0）。
 *
 * <p>保持寄存器两块，读取必须完整落在所属块内（跨块读取返回异常码 0x02）：
 * <ul>
 *   <li>控制/状态块 {@code 0x0000~0x0004}：{@code 0x0000~0x0001} 保留只读；
 *       {@code 0x0002} 紧急制动（写 0 触发）；{@code 0x0003} 零点质控（写 0 开始 / 1 关闭）；
 *       {@code 0x0004} 流量质控（写 0 开始 / 1 关闭）。读回状态值：0=工作中、1=成功、2=失败。</li>
 *   <li>实时数据块 {@code 0x0100~0x011E} 共 31 个寄存器：运行时间、继电器 1~4、主/旁路球阀、
 *       控温板温度/机箱温度、湿度/压力、工况/标况流量、斜率 K（slope）、截距 B（intercept）；浮点为 IEEE754 单精度 ABCD。</li>
 * </ul>
 *
 * <p><b>读写语义：</b>写入值是命令、读回值是执行状态，共用同一地址但含义不同。命令被接受后
 * 状态寄存器先置 0（工作中）；PC 读对应寄存器时 ARM 才判断球阀并更新为 1 成功 / 2 失败。
 * 因此设备层将命令属性（写）与状态属性（轮询读）分开暴露，后续质控流程通过状态属性轮询收敛。
 *
 * <p><b>轮询：</b>周期读取控制/状态块（3 个寄存器）与实时数据块（31 个寄存器），两段均为独立
 * 读请求；任一失败整轮置故障态且不刷新 lastUpdated（在线判定语义同 SMS8240）。
 *
 * <p><b>启动回正：</b>平台重启但板子未断电时可能停留在质控流路。启动延迟后读取实时球阀位，
 * 若非安全位（主路开=1、旁路关=0）则写 {@code 0x0002=0} 紧急制动；可经 {@code restore_safe_on_start}
 * 关闭，延迟定时器随设备移除 sweep 撤销。
 *
 * @author cohobo
 */
public class SMS8220V2Device extends SmsDeviceBase {

    /** 型号标识：{@code CLASS_MODEL_MAP}、逻辑映射与 README 共用这一处字面量。 */
    public static final String MODEL = "SMS8220V2";

    /** 出厂采集节律（秒）：按管理端刷新频率采集，轮询不快于 1s。 */
    public static final int FACTORY_POLL_INTERVAL_SEC = 5;

    // ---- 控制/状态寄存器 ----
    static final int REG_EMERGENCY_BRAKE = 0x0002;
    static final int REG_ZERO_QC = 0x0003;
    static final int REG_FLOW_QC = 0x0004;
    static final int REG_CONTROL_START = REG_EMERGENCY_BRAKE;
    static final int REG_CONTROL_COUNT = 3; // 0x0002~0x0004

    // ---- 实时数据块 ----
    static final int REG_REALTIME_START = 0x0100;
    static final int REG_REALTIME_COUNT = 0x001F; // 31 个寄存器

    // ---- 实时块内索引（寄存器偏移）----
    static final int IDX_RUNTIME_HI = 0;
    static final int IDX_RUNTIME_LO = 1;
    static final int IDX_RELAY_1_2 = 2;
    static final int IDX_RELAY_3_4 = 3;
    static final int IDX_BALL_VALVE_1_2 = 4;
    static final int IDX_CONTROL_BOARD_TEMP = 5;
    static final int IDX_CASE_TEMP = 7;
    static final int IDX_AMBIENT_TEMP = 9;
    static final int IDX_AMBIENT_HUMIDITY = 11;
    static final int IDX_AMBIENT_PRESSURE = 13;
    static final int IDX_WORKING_FLOW = 15;
    static final int IDX_STANDARD_FLOW = 17;
    static final int IDX_TEMPERATURE_VALUE = 19;
    static final int IDX_ABSOLUTE_PRESSURE = 21;
    static final int IDX_STANDARD_TEMP = 23;
    static final int IDX_STANDARD_PRESSURE = 25;
    static final int IDX_SLOPE = 27;
    static final int IDX_INTERCEPT = 29;

    // ---- 命令/状态值 ----
    public static final String CMD_START = "start";
    public static final String CMD_STOP = "stop";
    public static final String CMD_EMERGENCY_STOP = "emergency_stop";

    public static final int STATUS_WORKING = 0;
    public static final int STATUS_SUCCESS = 1;
    public static final int STATUS_FAILED = 2;

    public static final int VALVE_CLOSED = 0;
    public static final int VALVE_OPEN = 1;
    public static final int VALVE_ABNORMAL = 2;
    public static final int VALVE_MOVING = 3;

    // ---- 物理属性 ID ----
    static final String A_ZERO_QC_COMMAND = "zero_qc_command";
    static final String A_FLOW_QC_COMMAND = "flow_qc_command";
    static final String A_EMERGENCY_STOP_COMMAND = "emergency_stop_command";

    static final String A_ZERO_QC_STATUS = "zero_qc_status";
    static final String A_FLOW_QC_STATUS = "flow_qc_status";
    static final String A_EMERGENCY_BRAKE_STATUS = "emergency_brake_status";

    static final String A_RUNTIME_SECONDS = "runtime_seconds";
    static final String A_RELAY_1 = "relay_1";
    static final String A_RELAY_2 = "relay_2";
    static final String A_RELAY_3 = "relay_3";
    static final String A_RELAY_4 = "relay_4";
    static final String A_MAIN_VALVE_STATE = "main_valve_state";
    static final String A_BYPASS_VALVE_STATE = "bypass_valve_state";
    static final String A_CONTROL_BOARD_TEMP = "control_board_temp";
    static final String A_CASE_TEMP = "case_temp";
    static final String A_AMBIENT_TEMP = "ambient_temp";
    static final String A_AMBIENT_HUMIDITY = "ambient_humidity";
    static final String A_AMBIENT_PRESSURE = "ambient_pressure";
    static final String A_WORKING_FLOW = "working_flow";
    static final String A_STANDARD_FLOW = "standard_flow";
    static final String A_TEMPERATURE_VALUE = "temperature_value";
    static final String A_ABSOLUTE_PRESSURE = "absolute_pressure";
    static final String A_STANDARD_TEMP = "standard_temp";
    static final String A_STANDARD_PRESSURE = "standard_pressure";
    static final String A_SLOPE = "slope";
    static final String A_INTERCEPT = "intercept";

    private static final EndianConverter ENDIAN = new BigEndianConverter();

    /** 启动时是否自动恢复安全流路（主路开、旁路关）。 */
    private boolean restoreSafeOnStart = true;

    /**
     * 启动回正延迟（毫秒）。包可见 volatile 测试缝：单测注入短延迟，验证「设备 stop +
     * 框架 sweep 后待发回正拍被撤销」，不必等生产 10s。
     */
    static volatile long restoreSafeDelayMs = 10_000L;

    public SMS8220V2Device(ConfigEntry entry) {
        super(entry);
    }

    @Override
    public void load(EcatCore core) {
        super.load(core);
        pollIntervalMs = resolvePollIntervalMs(config, FACTORY_POLL_INTERVAL_SEC);
        this.restoreSafeOnStart = resolveRestoreSafeOnStart(config);
    }

    @Override
    public void init() {
        super.init();
        createAttributes();
    }

    @Override
    public void start() {
        ModbusPolling.on(this, modbusSource)
                .round(this::readAndUpdate)
                .every(pollIntervalMs, TimeUnit.MILLISECONDS)
                .start();

        if (restoreSafeOnStart) {
            // 可撤销延迟：设备移除 sweep 撤销待发回正拍（同 SMS8240 / ParticulateZeroChecker 范式）
            ModbusSdkTimers.delay(this, restoreSafeDelayMs).thenRun(this::restoreSafeBestEffort);
        }
    }

    @Override
    public void stop() {
        // 轮询生命周期已由 ModbusPolling SDK 内绑 RemovalHost（设备移除 sweep）收尾；停机不写寄存器
    }

    private void createAttributes() {
        // 命令属性（写单寄存器）：start/stop -> 0/1；紧急制动 emergency_stop -> 0
        setAttribute(new SMS8220V2QcCommandAttribute(A_ZERO_QC_COMMAND, AttributeClass.DISPATCH_COMMAND,
                modbusSource, REG_ZERO_QC, commandValues(CMD_START, 0, CMD_STOP, 1)));
        setAttribute(new SMS8220V2QcCommandAttribute(A_FLOW_QC_COMMAND, AttributeClass.DISPATCH_COMMAND,
                modbusSource, REG_FLOW_QC, commandValues(CMD_START, 0, CMD_STOP, 1)));
        setAttribute(new SMS8220V2QcCommandAttribute(A_EMERGENCY_STOP_COMMAND, AttributeClass.DISPATCH_COMMAND,
                modbusSource, REG_EMERGENCY_BRAKE, commandValues(CMD_EMERGENCY_STOP, 0)));

        // 状态属性（轮询读 0x0002~0x0004）：0 工作中 / 1 成功 / 2 失败（选项中文含义由 strings.json 提供）
        setAttribute(selectAttr(A_EMERGENCY_BRAKE_STATUS, "0", "1", "2"));
        setAttribute(selectAttr(A_ZERO_QC_STATUS, "0", "1", "2"));
        setAttribute(selectAttr(A_FLOW_QC_STATUS, "0", "1", "2"));

        // 实时数据属性
        setAttribute(new NumericAttribute(A_RUNTIME_SECONDS, AttributeClass.VALUE,
                TimeDeltaUnit.SECOND, TimeDeltaUnit.SECOND, 0, false, false));

        setAttribute(selectAttr(A_RELAY_1, "0", "1"));
        setAttribute(selectAttr(A_RELAY_2, "0", "1"));
        setAttribute(selectAttr(A_RELAY_3, "0", "1"));
        setAttribute(selectAttr(A_RELAY_4, "0", "1"));
        setAttribute(selectAttr(A_MAIN_VALVE_STATE, "0", "1", "2", "3"));
        setAttribute(selectAttr(A_BYPASS_VALVE_STATE, "0", "1", "2", "3"));

        setAttribute(floatAttr(A_CONTROL_BOARD_TEMP, AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, 2, IDX_CONTROL_BOARD_TEMP));
        setAttribute(floatAttr(A_CASE_TEMP, AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, 2, IDX_CASE_TEMP));
        setAttribute(floatAttr(A_AMBIENT_TEMP, AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, 2, IDX_AMBIENT_TEMP));
        setAttribute(floatAttr(A_AMBIENT_HUMIDITY, AttributeClass.HUMIDITY, RatioUnit.PERCENT, 2, IDX_AMBIENT_HUMIDITY));
        setAttribute(floatAttr(A_AMBIENT_PRESSURE, AttributeClass.PRESSURE, PressureUnit.KPA, 3, IDX_AMBIENT_PRESSURE));
        setAttribute(floatAttr(A_WORKING_FLOW, AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, 3, IDX_WORKING_FLOW));
        setAttribute(floatAttr(A_STANDARD_FLOW, AttributeClass.FLOW, LiterFlowUnit.L_PER_MINUTE, 3, IDX_STANDARD_FLOW));
        setAttribute(floatAttr(A_TEMPERATURE_VALUE, AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, 2, IDX_TEMPERATURE_VALUE));
        setAttribute(floatAttr(A_ABSOLUTE_PRESSURE, AttributeClass.PRESSURE, PressureUnit.KPA, 3, IDX_ABSOLUTE_PRESSURE));
        setAttribute(floatAttr(A_STANDARD_TEMP, AttributeClass.TEMPERATURE, TemperatureUnit.CELSIUS, 2, IDX_STANDARD_TEMP));
        setAttribute(floatAttr(A_STANDARD_PRESSURE, AttributeClass.PRESSURE, PressureUnit.KPA, 3, IDX_STANDARD_PRESSURE));
        setAttribute(floatAttr(A_SLOPE, AttributeClass.VALUE, null, 4, IDX_SLOPE));
        setAttribute(floatAttr(A_INTERCEPT, AttributeClass.VALUE, null, 4, IDX_INTERCEPT));
    }

    private static Map<String, Integer> commandValues(Object... pairs) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    /** 继电器/球阀/质控状态等枚举属性：只读字符串选项，选项中文含义由 strings.json 的 *_options 提供。 */
    private StringSelectAttribute selectAttr(String id, String... options) {
        return new StringSelectAttribute(id, AttributeClass.STATUS, false, Arrays.asList(options));
    }

    private ModbusFloatAttribute floatAttr(String id, AttributeClass attrClass, UnitInfo unit,
                                           int precision, int registerAddress) {
        return new ModbusFloatAttribute(id, attrClass, unit, unit, precision,
                false, false, modbusSource, (short) registerAddress, ENDIAN);
    }

    // ==================== 轮询与解析 ====================

    CompletableFuture<Boolean> readAndUpdate(ModbusSource source) {
        return source.readHoldingRegisters(REG_CONTROL_START, REG_CONTROL_COUNT)
                .thenCompose(controlResp -> {
                    short[] controlRegs = validRegisters(controlResp, REG_CONTROL_COUNT, "控制/状态块");
                    if (controlRegs == null) {
                        setAllMalfunction();
                        return CompletableFuture.completedFuture(false);
                    }
                    if (!applyStatusRegisters(controlRegs)) {
                        return CompletableFuture.completedFuture(false);
                    }
                    return source.readHoldingRegisters(REG_REALTIME_START, REG_REALTIME_COUNT)
                            .thenApply(dataResp -> {
                                short[] dataRegs = validRegisters(dataResp, REG_REALTIME_COUNT, "实时数据块");
                                if (dataRegs == null) {
                                    setAllMalfunction();
                                    return false;
                                }
                                if (!applyRealtimeRegisters(dataRegs)) {
                                    setAllMalfunction();
                                    return false;
                                }
                                refreshCommandOnlineStatus();
                                this.deviceStatus = DeviceStatus.MEASURE;
                                commitPollState();
                                return true;
                            });
                })
                .exceptionally(ex -> {
                    log.warn("SMS8220V2Device " + getId() + " 轮询读取异常: " + ex.getMessage(), ex);
                    setAllMalfunction();
                    return false;
                });
    }

    private short[] validRegisters(ReadHoldingRegistersResponse response, int expected, String blockName) {
        if (response == null) {
            log.warn("SMS8220V2Device " + getId() + " " + blockName + "读取失败: 无响应");
            return null;
        }
        if (response.isException()) {
            log.warn("SMS8220V2Device " + getId() + " " + blockName + "读取失败: " + response.getExceptionMessage());
            return null;
        }
        short[] data = response.getShortData();
        if (data == null || data.length < expected) {
            log.warn("SMS8220V2Device " + getId() + " " + blockName + "读取失败: 返回寄存器数不足，期望=" + expected
                    + "，实际=" + (data == null ? 0 : data.length));
            return null;
        }
        return data;
    }

    /**
     * 解析控制/状态寄存器块（{@code 0x0002~0x0004}）：[紧急制动, 零点质控, 流量质控]，
     * 每项只允许 0/1/2。供单测直接注入寄存器数据。
     */
    boolean applyStatusRegisters(short[] regs) {
        if (regs == null || regs.length < REG_CONTROL_COUNT) {
            log.warn("SMS8220V2Device " + getId() + " 状态寄存器数据长度不足: 期望=" + REG_CONTROL_COUNT
                    + "，实际=" + (regs == null ? 0 : regs.length));
            return false;
        }
        int brake = regs[0] & 0xFFFF;
        int zero = regs[1] & 0xFFFF;
        int flow = regs[2] & 0xFFFF;
        if (!isValidStatus(brake) || !isValidStatus(zero) || !isValidStatus(flow)) {
            log.error("SMS8220V2Device " + getId() + " 协议异常状态寄存器值: emergencyBrake=" + brake
                    + ", zeroQc=" + zero + ", flowQc=" + flow);
            setAllMalfunction();
            return false;
        }
        updateSelect(A_EMERGENCY_BRAKE_STATUS, String.valueOf(brake));
        updateSelect(A_ZERO_QC_STATUS, String.valueOf(zero));
        updateSelect(A_FLOW_QC_STATUS, String.valueOf(flow));
        return true;
    }

    private static boolean isValidStatus(int value) {
        return value == STATUS_WORKING || value == STATUS_SUCCESS || value == STATUS_FAILED;
    }

    /**
     * 解析实时数据块（{@code 0x0100~0x011E}，31 个寄存器）。供单测直接注入寄存器数据。
     */
    boolean applyRealtimeRegisters(short[] regs) {
        if (regs == null || regs.length < REG_REALTIME_COUNT) {
            log.warn("SMS8220V2Device " + getId() + " 实时数据寄存器长度不足: 期望=" + REG_REALTIME_COUNT
                    + "，实际=" + (regs == null ? 0 : regs.length));
            return false;
        }
        try {
            long runtime = (((long) (regs[IDX_RUNTIME_HI] & 0xFFFF)) << 16) | (regs[IDX_RUNTIME_LO] & 0xFFFF);
            updateNumeric(A_RUNTIME_SECONDS, runtime, AttributeStatus.NORMAL);

            int relay12 = regs[IDX_RELAY_1_2] & 0xFFFF;
            int relay34 = regs[IDX_RELAY_3_4] & 0xFFFF;
            int r1 = (relay12 >>> 8) & 0xFF;
            int r2 = relay12 & 0xFF;
            int r3 = (relay34 >>> 8) & 0xFF;
            int r4 = relay34 & 0xFF;
            if (!isValidRelayState(r1) || !isValidRelayState(r2)
                    || !isValidRelayState(r3) || !isValidRelayState(r4)) {
                log.error("SMS8220V2Device " + getId() + " 协议异常继电器状态值: relay=("
                        + r1 + "," + r2 + "," + r3 + "," + r4 + ")");
                return false;
            }
            updateSelect(A_RELAY_1, String.valueOf(r1));
            updateSelect(A_RELAY_2, String.valueOf(r2));
            updateSelect(A_RELAY_3, String.valueOf(r3));
            updateSelect(A_RELAY_4, String.valueOf(r4));

            int valves = regs[IDX_BALL_VALVE_1_2] & 0xFFFF;
            int mainValve = (valves >>> 8) & 0xFF;
            int bypassValve = valves & 0xFF;
            if (!isValidValveState(mainValve) || !isValidValveState(bypassValve)) {
                log.error("SMS8220V2Device " + getId() + " 协议异常球阀状态值: main=" + mainValve
                        + ", bypass=" + bypassValve);
                return false;
            }
            updateSelect(A_MAIN_VALVE_STATE, String.valueOf(mainValve));
            updateSelect(A_BYPASS_VALVE_STATE, String.valueOf(bypassValve));

            updateFloat(A_CONTROL_BOARD_TEMP, regs, IDX_CONTROL_BOARD_TEMP);
            updateFloat(A_CASE_TEMP, regs, IDX_CASE_TEMP);
            updateFloat(A_AMBIENT_TEMP, regs, IDX_AMBIENT_TEMP);
            updateFloat(A_AMBIENT_HUMIDITY, regs, IDX_AMBIENT_HUMIDITY);
            updateFloat(A_AMBIENT_PRESSURE, regs, IDX_AMBIENT_PRESSURE);
            updateFloat(A_WORKING_FLOW, regs, IDX_WORKING_FLOW);
            updateFloat(A_STANDARD_FLOW, regs, IDX_STANDARD_FLOW);
            updateFloat(A_TEMPERATURE_VALUE, regs, IDX_TEMPERATURE_VALUE);
            updateFloat(A_ABSOLUTE_PRESSURE, regs, IDX_ABSOLUTE_PRESSURE);
            updateFloat(A_STANDARD_TEMP, regs, IDX_STANDARD_TEMP);
            updateFloat(A_STANDARD_PRESSURE, regs, IDX_STANDARD_PRESSURE);
            updateFloat(A_SLOPE, regs, IDX_SLOPE);
            updateFloat(A_INTERCEPT, regs, IDX_INTERCEPT);
            return true;
        } catch (Exception e) {
            log.error("SMS8220V2Device " + getId() + " 实时数据解析异常", e);
            return false;
        }
    }

    private static boolean isValidValveState(int value) {
        return value == VALVE_CLOSED || value == VALVE_OPEN || value == VALVE_ABNORMAL || value == VALVE_MOVING;
    }

    private static boolean isValidRelayState(int value) {
        return value == 0 || value == 1;
    }

    private void updateFloat(String id, short[] regs, int wordIndex) {
        AttributeAbility<?> attr = getAttrs().get(id);
        if (attr instanceof ModbusFloatAttribute) {
            float value = ENDIAN.shortsToFloat(regs[wordIndex], regs[wordIndex + 1]);
            ((ModbusFloatAttribute) attr).updateValue(value, AttributeStatus.NORMAL);
        }
    }

    private void updateNumeric(String id, double value, AttributeStatus status) {
        AttributeAbility<?> attr = getAttrs().get(id);
        if (attr instanceof NumericAttribute) {
            ((NumericAttribute) attr).updateValue(value, status);
        }
    }

    private void updateSelect(String id, String value) {
        AttributeAbility<?> attr = getAttrs().get(id);
        if (attr instanceof StringSelectAttribute) {
            ((StringSelectAttribute) attr).updateValue(value, AttributeStatus.NORMAL);
        }
    }

    // ==================== 启动回正 ====================

    private void restoreSafeBestEffort() {
        ModbusTransactionStrategy.executeWithLambda(modbusSource, this::restoreSafeInTransaction)
                .whenComplete((ok, ex) -> {
                    if (ex != null) {
                        log.warn("SMS8220V2Device " + getId() + " 启动回正异常(已抑制): " + ex.getMessage());
                    } else if (Boolean.FALSE.equals(ok)) {
                        log.warn("SMS8220V2Device " + getId() + " 启动回正未完成（读取或制动失败）");
                    }
                });
    }

    /**
     * 启动回正事务体：读实时块判断主/旁路球阀位；非安全位（主路开=1、旁路关=0）时写
     * {@code 0x0002=0} 紧急制动。安全位不发任何写。
     */
    CompletableFuture<Boolean> restoreSafeInTransaction(ModbusSource source) {
        return source.readHoldingRegisters(REG_REALTIME_START, REG_REALTIME_COUNT)
                .thenCompose(readResp -> {
                    short[] regs = validRegisters(readResp, REG_REALTIME_COUNT, "启动回正实时块");
                    if (regs == null) {
                        return CompletableFuture.completedFuture(Boolean.FALSE);
                    }
                    int valves = regs[IDX_BALL_VALVE_1_2] & 0xFFFF;
                    int mainValve = (valves >>> 8) & 0xFF;
                    int bypassValve = valves & 0xFF;
                    if (mainValve == VALVE_OPEN && bypassValve == VALVE_CLOSED) {
                        log.info("SMS8220V2Device " + getId() + " 启动回正检查: 已处于安全位(主路开/旁路关)");
                        return CompletableFuture.completedFuture(Boolean.TRUE);
                    }
                    log.info("SMS8220V2Device " + getId() + " 启动回正检查: 非安全位(main=" + mainValve
                            + ", bypass=" + bypassValve + ")，下发紧急制动 0x0002=0");
                    return source.writeRegister(REG_EMERGENCY_BRAKE, 0)
                            .thenCompose(writeResp -> {
                                if (writeResp == null || writeResp.isException()) {
                                    log.warn("SMS8220V2Device " + getId() + " 启动回正紧急制动失败: "
                                            + (writeResp == null ? "无响应" : writeResp.getExceptionMessage()));
                                    return CompletableFuture.completedFuture(Boolean.FALSE);
                                }
                                log.info("SMS8220V2Device " + getId() + " 启动回正紧急制动已下发");
                                return CompletableFuture.completedFuture(Boolean.TRUE);
                            });
                });
    }

    /** 轮询成功时刷新命令属性在线状态（保持命令值不变，置 NORMAL 并刷新更新时间）。 */
    private void refreshCommandOnlineStatus() {
        for (AttributeAbility<?> attr : getAttrs().values()) {
            if (attr instanceof SMS8220V2QcCommandAttribute) {
                ((SMS8220V2QcCommandAttribute) attr).refreshOnlineStatus();
            }
        }
    }

    private void setAllMalfunction() {
        // 命令属性是写命令入口，不代表测量值：通讯失败时不置 MALFUNCTION（避免控件显示“运行不良”），
        // 由停止刷新后在界面侧按超时自然判离线；测量/状态属性照常置 MALFUNCTION。
        for (AttributeAbility<?> a : getAttrs().values()) {
            if (!(a instanceof SMS8220V2QcCommandAttribute)) {
                a.setStatus(AttributeStatus.MALFUNCTION);
            }
        }
        this.deviceStatus = DeviceStatus.ALARM;
        // 通讯失败不得刷新 lastUpdated（online 依赖超时判离线）
    }

    // ==================== 配置解析 ====================

    private boolean resolveRestoreSafeOnStart(Map<String, Object> config) {
        Object raw = config == null ? null : config.get("restore_safe_on_start");
        if (raw == null) {
            return true;
        }
        if (raw instanceof Boolean) {
            return (Boolean) raw;
        }
        String text = raw.toString().trim();
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        log.warn("SMS8220V2Device " + getId() + " restore_safe_on_start 非法('" + raw + "')，按 true 处理");
        return true;
    }
}
