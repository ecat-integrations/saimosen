package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.AttributeClass;
import com.ecat.core.State.NumericAttribute;
import com.ecat.core.State.TextAttribute;
import com.ecat.core.State.Unit.*;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.integration.ModbusIntegration.ModbusSource;
import com.ecat.integration.ModbusIntegration.Sdk.ModbusPolling;
import com.ecat.integration.ModbusIntegration.ModbusTransactionStrategy;
import com.ecat.integration.ModbusIntegration.Tools;

import java.util.HashMap;
import java.util.function.LongSupplier;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * SMS 8500 CO自动分析仪 - Saimosen
 * 基于022-通讯协议-CO2025_0819实现
 * 支持校准状态读取和设置功能
 *
 * @version 1.0.0
 * @author caohongbo
 */
public class CODevice extends SmsDeviceBase {

    private static final String STATUS_PREFIX = "co";

    // 数据段配置
    private static final Map<String, DataSegment> SEGMENT_CONFIG = new HashMap<>();
    static {
        SEGMENT_CONFIG.put("float_params", new DataSegment(0, 40, "float参数")); // 20个float参数，40个寄存器
        SEGMENT_CONFIG.put("u16_params", new DataSegment(60, 13, "U16参数")); // 13个U16参数，13个寄存器
        // 校准通讯协议 - 1000~1006地址段
        SEGMENT_CONFIG.put("zero_calibration_start", new DataSegment(0x3E8, 1, "零点校准开始"));  // 1000 - 只写
        SEGMENT_CONFIG.put("zero_calibration_confirm", new DataSegment(0x3E9, 1, "零点校准确认"));  // 1001 - 只写
        SEGMENT_CONFIG.put("zero_calibration_cancel", new DataSegment(0x3EA, 1, "零点校准取消"));  // 1002 - 只写
        SEGMENT_CONFIG.put("span_calibration_start", new DataSegment(0x3EB, 1, "跨度校准开始"));   // 1003 - 可读可写
        SEGMENT_CONFIG.put("span_calibration_confirm", new DataSegment(0x3EC, 1, "跨度校准确认"));  // 1004 - 只写
        SEGMENT_CONFIG.put("span_calibration_cancel", new DataSegment(0x3ED, 1, "跨度校准取消"));  // 1005 - 只写
        SEGMENT_CONFIG.put("calibration_status", new DataSegment(0x3EE, 1, "校准状态"));  // 1006 - 可读
    }

    private static final String[] FLOAT_ATTR_NAMES = {
            "co", "measure_volt", "ref_volt", "measure_dark_current", "ref_dark_current",
            "slope", "intercept", "sample_press", "pump_press", "sample_flow",
            "negative_temp_coefficient", "correlation_wheel_temp", "scrubber_temp",
            "negative_temp_coefficient_corr", "correlation_wheel_temp_corr", "scrubber_temp_corr",
            "sample_press_corr", "pump_press_corr", "sample_flow_corr", "host_calc_measure_ref"
    };

    private static final String[] U16_ATTR_NAMES = {
            "voltage_12v", "voltage_15v", "voltage_3v3", "voltage_5v",
            "optical_chamber_relay_status", "scrubber_relay_status", "correlation_wheel_relay_status",
            "sample_cal_relay_status", "auto_zero_value_relay_status", "start_dark_current_test",
            "start_dark_current_param_storage", "sample_cal_status", "fault_code"
    };

    public CODevice(ConfigEntry entry) {
        super(entry);
    }

    @Override
    public void init() {
        super.init();
        createAttributes();
    }

    @Override
    public void start() {
        // 周期轮询（pollIntervalMs，生产默认 5s）：调度注册/源锁/锁忙跳过/异常韧性/统一日志全部由 ModbusPolling SDK
        // 托管，设备类只提供 round（多段并行读在单事务内 FIFO 单飞）
        ModbusPolling.on(this, modbusSource)
                .round(this::readAndUpdate)
                .every(pollIntervalMs, TimeUnit.MILLISECONDS)
                .start();
    }

    @Override
    public void stop() {
        // 轮询生命周期已由 ModbusPolling SDK 内绑 RemovalHost（设备移除 sweep）收尾
    }

    @Override
    public void release() {
        stop();
        super.release();
    }

    /**
     * 并行读取
     * 1. 并行读取：多个数据段同时读取，提升性能
     * 2. 统一处理：所有数据读取完成后统一处理
     */
    CompletableFuture<Boolean> readAndUpdate(ModbusSource source) {
        
        // 并行读取所有数据段，每个段独立处理失败情况
        CompletableFuture<SegmentData> floatDataFuture = readSegment(source, "float_params")
                .thenApply(this::parseFloatData)
                .handle((result, throwable) -> {
                    if (throwable != null) {
                        log.warn("CODevice " + getId() + " - Float data segment failed: " + throwable.getMessage());
                        return null; // 返回null表示失败
                    }
                    return result;
                });

        CompletableFuture<SegmentData> u16DataFuture = readSegment(source, "u16_params")
                .thenApply(this::parseU16Data)
                .handle((result, throwable) -> {
                    if (throwable != null) {
                        log.warn("CODevice " + getId() + " - U16 data segment failed: " + throwable.getMessage());
                        return null; // 返回null表示失败
                    }
                    return result;
                });

        // 读取可读的校准参数
        CompletableFuture<SegmentData> spanCalibConcentrationFuture = readSegment(source, "span_calibration_start")
                .thenApply(this::parseSpanCalibrationConcentration)
                .handle((result, throwable) -> {
                    if (throwable != null) {
                        log.warn("CODevice " + getId() + " - Span calibration data segment failed: " + throwable.getMessage());
                        return null; // 返回null表示失败
                    }
                    return result;
                });

        CompletableFuture<SegmentData> instrumentCalibStatusFuture = readSegment(source, "calibration_status")
                .thenApply(this::parseInstrumentCalibrationStatus)
                .handle((result, throwable) -> {
                    if (throwable != null) {
                        log.warn("CODevice " + getId() + " - Calibration status data segment failed: " + throwable.getMessage());
                        return null; // 返回null表示失败
                    }
                    return result;
                });

        // 等待所有数据读取完成，但不要求全部成功
        return CompletableFuture.allOf(floatDataFuture, u16DataFuture, spanCalibConcentrationFuture, instrumentCalibStatusFuture)
                .thenApply(v -> {
                    try {
                        // 获取所有数据，允许部分为null
                        SegmentData floatData = floatDataFuture.join();
                        SegmentData u16Data = u16DataFuture.join();
                        SegmentData spanCalibConcentration = spanCalibConcentrationFuture.join();
                        SegmentData instrumentCalibStatus = instrumentCalibStatusFuture.join();
                        
                        // 统计成功的数据段
                        int successCount = 0;
                        int totalCount = 4;
                        
                        if (floatData != null) successCount++;
                        if (u16Data != null) successCount++;
                        if (spanCalibConcentration != null) successCount++;
                        if (instrumentCalibStatus != null) successCount++;
                        
                        if (floatData == null) {
                            log.warn("CODevice " + getId()
                                    + " - Primary measurement segment failed, skip attribute update (online detection relies on lastUpdated)");
                            return false;
                        }

                        // 处理校准状态（如果成功读取）
                        if (instrumentCalibStatus != null) {
                            processCalibrationStatus(instrumentCalibStatus);
                        }

                        updateAllAttributes(floatData, u16Data, spanCalibConcentration, instrumentCalibStatus);
                        commitPollState();

                        if (successCount == totalCount) {
                        } else {
                            log.warn("CODevice " + getId() + " - Partial success: " + successCount + "/" + totalCount + " segments updated, device status: " + deviceStatus.getStatusName());
                        }

                        return true;

                    } catch (Exception e) {
                        log.error("CODevice data processing failed: " + e.getMessage());
                        return false;
                    }
                });
    }

    /**
     * 读取单个数据段
     * 
     * @param source Modbus源
     * @param segmentName 段名称
     * @return 原始数据
     */
    private CompletableFuture<short[]> readSegment(ModbusSource source, String segmentName) {
        DataSegment segment = SEGMENT_CONFIG.get(segmentName);
        return source.readHoldingRegisters(segment.startAddress, segment.count)
                .thenApply(response -> {
                    short[] data = response.getShortData();
                    if (data == null || data.length == 0) {
                        throw new IllegalStateException(segment.description + " data is null or empty");
                    }
                    return data;
                });
    }

    public SegmentData parseFloatDataforTest(short[] rawData) {
        return parseFloatData(rawData);
    }
    
    public SegmentData parseU16DataforTest(short[] rawData) {
        return parseU16Data(rawData);
    }

    /**
     * 解析float数据
     * 
     * @param rawData 原始数据
     * @return 解析后的段数据
     */
    private SegmentData parseFloatData(short[] rawData) {
        double[] values = new double[rawData.length / 2];  // 每个float参数占用2个寄存器
        for (int i = 0; i < values.length; i++) {
            // 设备寄存器布局 = BADC(高字在前 + 字内字节交换):此处反转参数 (secondReg, firstReg) 调
            // convertLittleEndianByteSwapToFloat(方法本身=DCBA),净效果 BADC。勿凭方法名误判 CDAB——
            // 实测 O3 [0xBF3E,0xFB7C]→0.374 见 modbus 集成 RealDeviceByteOrderTest#saimosenO3IsBadc。
            values[i] = Tools.convertLittleEndianByteSwapToFloat(rawData[i*2+1], rawData[i*2]);
        }
        DataSegment segment = SEGMENT_CONFIG.get("float_params");
        SmsSegmentLogHelper.logFloatSegment(log, "CODevice", getId(), "float_params",
                segment.startAddress, rawData, FLOAT_ATTR_NAMES, values);
        return new SegmentData("float_params", values);
    }

    /**
     * 解析U16数据
     * 
     * @param rawData 原始数据
     * @return 解析后的段数据
     */
    private SegmentData parseU16Data(short[] rawData) {
        double[] values = new double[rawData.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = rawData[i] & 0xFFFF;
        }
        DataSegment segment = SEGMENT_CONFIG.get("u16_params");
        SmsSegmentLogHelper.logU16Segment(log, "CODevice", getId(), "u16_params",
                segment.startAddress, rawData, U16_ATTR_NAMES, values);
        return new SegmentData("u16_params", values);
    }

    /**
     * 解析跨度校准浓度数据
     * 
     * @param rawData 原始数据
     * @return 解析后的段数据
     */
    private SegmentData parseSpanCalibrationConcentration(short[] rawData) {
        double[] values = new double[1];
        values[0] = rawData.length > 0 ? rawData[0] : 0.0;
        DataSegment segment = SEGMENT_CONFIG.get("span_calibration_start");
        SmsSegmentLogHelper.logScalarSegment(log, "CODevice", getId(), "span_calibration_start",
                segment.startAddress, rawData, "calibration_concentration", values[0]);
        return new SegmentData("calibration_concentration", values);
    }

    /**
     * 解析仪器校准状态数据
     * 
     * @param rawData 原始数据
     * @return 解析后的段数据
     */
    private SegmentData parseInstrumentCalibrationStatus(short[] rawData) {
        double[] values = new double[1];
        values[0] = rawData.length > 0 ? rawData[0] : 0;
        DataSegment segment = SEGMENT_CONFIG.get("calibration_status");
        SmsSegmentLogHelper.logScalarSegment(log, "CODevice", getId(), "calibration_status",
                segment.startAddress, rawData, "calibration_status", values[0]);
        return new SegmentData("calibration_status", values);
    }

    /**
     * 处理校准状态
     * 
     * @param calibData 校准数据
     */
    private void processCalibrationStatus(SegmentData calibData) {
        short calibrationStatus = (short) calibData.values[0];
        deviceStatus = parseDeviceStatus(calibrationStatus);
    }

    /**
     * 更新所有属性
     * 
     * @param floatData float数据
     * @param u16Data U16数据
     * @param spanCalibConcentration 跨度校准浓度数据
     * @param instrumentCalibStatus 仪器校准状态数据
     */
    private void updateAllAttributes(SegmentData floatData, SegmentData u16Data, 
                                   SegmentData spanCalibConcentration, SegmentData instrumentCalibStatus) {
        AttributeStatus autoStatus = mapToAttributeStatus(deviceStatus);
        if (floatData == null && u16Data == null && spanCalibConcentration == null && instrumentCalibStatus == null) {
            autoStatus = AttributeStatus.MALFUNCTION;
        }

        // 先更新报警，再判定状态（优先级：手动 > 报警 > 仪器自动状态）
        if (u16Data != null) {
            updateAlarmInfo(u16Data.values[12], SmsAlarmMessages.CO_ACTIVE, AttributeStatus.NORMAL);
        }

        AttributeStatus baseStatus = determineAttributeStatus(autoStatus, STATUS_PREFIX + "_manual_status", "general_alarm");
        updateReadonlyStatusAttribute(STATUS_PREFIX + "_status", baseStatus);

        updateFloatAttributes(floatData.values, baseStatus);

        if (u16Data != null) {
            updateU16Attributes(u16Data.values, baseStatus);
        }

        if (spanCalibConcentration != null || instrumentCalibStatus != null) {
            updateCalibrationAttributes(spanCalibConcentration, instrumentCalibStatus, baseStatus);
        }
        // 属性更新完成后再同步设备级显示状态，避免影响校准浓度等依赖仪器模式的计算
        syncDeviceStatusIfOverridden(autoStatus, baseStatus);
    }

    /**
     * 更新float属性
     * 
     * @param values 数值数组
     * @param status 属性状态
     */
    private void updateFloatAttributes(double[] values, AttributeStatus status) {
        updateAttribute("co", values[0], status);
        updateAttribute("measure_volt", values[1], status);
        updateAttribute("ref_volt", values[2], status);
        updateAttribute("measure_dark_current", values[3], status);
        updateAttribute("ref_dark_current", values[4], status);
        updateAttribute("slope", values[5], status);
        updateAttribute("intercept", values[6], status);
        updateAttribute("sample_press", values[7], status);
        updateAttribute("pump_press", values[8], status);
        updateAttribute("sample_flow", values[9], status);
        updateAttribute("negative_temp_coefficient", values[10], status);
        updateAttribute("correlation_wheel_temp", values[11], status);
        updateAttribute("scrubber_temp", values[12], status);
        updateAttribute("negative_temp_coefficient_corr", values[13], status);
        updateAttribute("correlation_wheel_temp_corr", values[14], status);
        updateAttribute("scrubber_temp_corr", values[15], status);
        updateAttribute("sample_press_corr", values[16], status);
        updateAttribute("pump_press_corr", values[17], status);
        updateAttribute("sample_flow_corr", values[18], status);
        updateAttribute("host_calc_measure_ref", values[19], status);
    }

    /**
     * 更新U16属性
     * 
     * @param values 数值数组
     * @param status 属性状态
     */
    private void updateU16Attributes(double[] values, AttributeStatus status) {
        updateAttribute("voltage_12v", values[0], status);
        updateAttribute("voltage_15v", values[1], status);
        updateAttribute("voltage_3v3", values[2], status);
        updateAttribute("voltage_5v", values[3], status);
        updateAttribute("optical_chamber_relay_status", values[4], status);
        updateAttribute("scrubber_relay_status", values[5], status);
        updateAttribute("correlation_wheel_relay_status", values[6], status);
        updateAttribute("sample_cal_relay_status", values[7], status);
        updateAttribute("auto_zero_value_relay_status", values[8], status);
        updateAttribute("start_dark_current_test", values[9], status);
        updateAttribute("start_dark_current_param_storage", values[10], status);
        updateAttribute("sample_cal_status", values[11], status);
        updateAlarmInfo(values[12], SmsAlarmMessages.CO_ACTIVE, status);
        updateAttribute("fault_code", values[12], status);
    }

    /**
     * 更新校准属性
     * 
     * @param spanCalibConcentration 跨度校准浓度数据
     * @param instrumentCalibStatus 仪器校准状态数据
     * @param status 属性状态
     */
    // 测试时钟缝：默认系统时钟，包级可重写（单测确定性推过写后保护窗，禁 sleep）
    LongSupplier clockSupplier = System::currentTimeMillis;

    private static final long CALIBRATION_WRITE_PROTECTION_MS = 2000; // 写后 2s 保护期
    private volatile Double lastWrittenCalibrationValue = null;
    private volatile long lastCalibrationWriteTime = 0;

    private void updateCalibrationAttributes(SegmentData spanCalibConcentration,
                                           SegmentData instrumentCalibStatus, AttributeStatus status) {
        // 更新仪器校准状态（可读）
        updateAttribute("calibration_status", instrumentCalibStatus.values[0], status);

        // 更新跨度校准浓度（可读可写）：设备寄存器保存的是设置值，读回即设置值——轮询直写读值，
        // 与 SO2/O3/NO2 三个兄弟类一致。写后 2s 保护期内改用最近写入值：防设备尚未生效的窗口
        // 内轮询读到旧寄存器值（markCalibrationWrite 由命令属性在写 0x3EB 成功后反射调用）。
        double calibrationValue = spanCalibConcentration != null && spanCalibConcentration.values.length > 0
                ? spanCalibConcentration.values[0] : 0.0;
        boolean inWriteProtection = lastWrittenCalibrationValue != null
                && (clockSupplier.getAsLong() - lastCalibrationWriteTime) < CALIBRATION_WRITE_PROTECTION_MS;
        if (inWriteProtection) {
            calibrationValue = lastWrittenCalibrationValue;
        }
        updateAttribute("calibration_concentration", calibrationValue, status);
    }

    
    /**
     * 解析设备状态寄存器值
     * 
     * @param statusRegister 寄存器值
     * @return 设备状态枚举
     */
    private DeviceStatus parseDeviceStatus(short statusRegister) {
        switch (statusRegister) {
            case 0: return DeviceStatus.MEASURE;           // 正常测量模式
            case 1: return DeviceStatus.ZERO_CALIBRATION;  // 零点校准模式
            case 2: return DeviceStatus.SPAN_CALIBRATION;  // 跨度校准模式
            default: return DeviceStatus.UNKNOWN;
        }
    }

    /**
     * 将设备状态映射为属性状态
     * 
     * @param deviceStatus 设备状态
     * @return 属性状态
     */
    private AttributeStatus mapToAttributeStatus(DeviceStatus deviceStatus) {
        switch (deviceStatus) {
            case MEASURE:
                return AttributeStatus.NORMAL;
            case ZERO_CALIBRATION:
                return AttributeStatus.ZERO_CALIBRATION;
            case SPAN_CALIBRATION:
                return AttributeStatus.SPAN_CALIBRATION;
            case MAINTENANCE:
                return AttributeStatus.MAINTENANCE;
            case UNKNOWN:
            default:
                return AttributeStatus.EMPTY;
        }
    }
    
    /**
     * 标记一次校准浓度写入：记录写入值与写入时刻，供写后 2s 保护期（updateCalibrationAttributes
     * 轮询时窗口内取写入值）使用。调用时机=0x3EB 写成功之后（写已终态），由命令属性反射调用；
     * 只记录保护时间窗，不置位在途标志（无对应清除点，置位即永久钉死校准浓度属性）。
     * @param concentration 写入的校准浓度值
     */
    public void markCalibrationWrite(double concentration) {
        lastWrittenCalibrationValue = concentration;
        lastCalibrationWriteTime = clockSupplier.getAsLong();
    }

    /**
     * 更新属性值
     * 
     * @param attrName 属性名称
     * @param value 属性值
     * @param status 属性状态
     */
    private void updateAttribute(String attrName, double value, AttributeStatus status) {
        NumericAttribute attr = (NumericAttribute) getAttrs().get(attrName);
        if (attr != null) {
            attr.updateValue(value, status);
        }
    }

    /**
     * 开始零点校准
     * 
     * @param concentration 零点校准浓度（通常为0）
     * @return 操作结果
     */
    public CompletableFuture<Boolean> startZeroCalibration(double concentration) {
        return ModbusTransactionStrategy.executeWithLambda(modbusSource, source -> {
            // 1. 设置校准模式为零点校准
            CompletableFuture<?> setModeFuture = source.writeRegister(0x3E8, 1);
            
            // 2. 设置零点校准浓度
            CompletableFuture<?> setConcentrationFuture = source.writeRegister(0x3E9, (int) concentration);
            
            // 3. 发送校准命令
            CompletableFuture<?> sendCommandFuture = source.writeRegister(0x3EA, 1);
            
            return CompletableFuture.allOf(setModeFuture, setConcentrationFuture, sendCommandFuture)
                    .thenApply(v -> {
                        log.info("CODevice " + getId() + " - Zero calibration started with concentration: " + concentration);
                        return true;
                    });
        }).exceptionally(throwable -> {
            log.error("CODevice " + getId() + " - Failed to start zero calibration: " + throwable.getMessage());
            return false;
        });
    }

    /**
     * 开始跨度校准
     * 
     * @param concentration 跨度校准浓度（通常为400ppm）
     * @return 操作结果
     */
    public CompletableFuture<Boolean> startSpanCalibration(double concentration) {
        return ModbusTransactionStrategy.executeWithLambda(modbusSource, source -> {
            // 1. 设置校准模式为跨度校准
            CompletableFuture<?> setModeFuture = source.writeRegister(0x3E8, 2);
            
            // 2. 设置跨度校准浓度
            CompletableFuture<?> setConcentrationFuture = source.writeRegister(0x3EB, (int) concentration);
            
            // 3. 发送校准命令
            CompletableFuture<?> sendCommandFuture = source.writeRegister(0x3EC, 1);
            
            return CompletableFuture.allOf(setModeFuture, setConcentrationFuture, sendCommandFuture)
                    .thenApply(v -> {
                        log.info("CODevice " + getId() + " - Span calibration started with concentration: " + concentration);
                        return true;
                    });
        }).exceptionally(throwable -> {
            log.error("CODevice " + getId() + " - Failed to start span calibration: " + throwable.getMessage());
            return false;
        });
    }

    /**
     * 停止校准
     * 
     * @return 操作结果
     */
    public CompletableFuture<Boolean> stopCalibration() {
        return ModbusTransactionStrategy.executeWithLambda(modbusSource, source -> {
            // 设置校准模式为测量模式
            return source.writeRegister(0x3E8, 0)
                    .thenApply(v -> {
                        log.info("CODevice " + getId() + " - Calibration stopped, back to measurement mode");
                        return true;
                    });
        }).exceptionally(throwable -> {
            log.error("CODevice " + getId() + " - Failed to stop calibration: " + throwable.getMessage());
            return false;
        });
    }

    /**
     * 读取跨度校准浓度
     * 
     * @return 跨度校准浓度值
     */
    public CompletableFuture<Double> readSpanCalibrationConcentration() {
        return modbusSource.readHoldingRegisters(0x3EB, 1)
                .thenApply(response -> {
                    short[] data = response.getShortData();
                    if (data != null && data.length > 0) {
                        double concentration = data[0];
                        log.info("CODevice " + getId() + " - Span calibration concentration: " + concentration);
                        return concentration;
                    }
                    return 0.0;
                })
                .exceptionally(throwable -> {
                    log.error("CODevice " + getId() + " - Failed to read span calibration concentration: " + throwable.getMessage());
                    return 0.0;
                });
    }

    /**
     * 创建属性（包含所有基本属性和校准相关属性）
     */
    private void createAttributes() {
        // 第一组参数（float类型）- 20个参数，与updateFloatAttributes顺序一致
        setAttribute(new NumericAttribute(
                "co", AttributeClass.CO,
                AirVolumeUnit.PPM,
                AirVolumeUnit.PPM,
                3, false, false));
        setAttribute(new NumericAttribute(
                "measure_volt", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                2, false, false));
        setAttribute(new NumericAttribute(
                "ref_volt", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                2, false, false));
        setAttribute(new NumericAttribute(
                "measure_dark_current", AttributeClass.CURRENT,
                NoConversionUnit.of("mA"),
                NoConversionUnit.of("mA"),
                1, false, false));
        setAttribute(new NumericAttribute(
                "ref_dark_current", AttributeClass.CURRENT,
                NoConversionUnit.of("mA"),
                NoConversionUnit.of("mA"),
                1, false, false));
        setAttribute(new NumericAttribute(
                "slope", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                3, false, true));
        setAttribute(new NumericAttribute(
                "intercept", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                3, false, true));
        setAttribute(new NumericAttribute(
                "sample_press", AttributeClass.PRESSURE,
                PressureUnit.KPA,
                PressureUnit.KPA,
                2, false, false));
        setAttribute(new NumericAttribute(
                "pump_press", AttributeClass.PUMP_P,
                PressureUnit.KPA,
                PressureUnit.KPA,
                2, false, false));
        setAttribute(new NumericAttribute(
                "sample_flow", AttributeClass.FLOW,
                LiterFlowUnit.ML_PER_MINUTE,
                LiterFlowUnit.ML_PER_MINUTE,
                1, false, false));
        setAttribute(new NumericAttribute(
                "negative_temp_coefficient", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, false));
        setAttribute(new NumericAttribute(
                "correlation_wheel_temp", AttributeClass.TEMPERATURE,
                TemperatureUnit.CELSIUS,
                TemperatureUnit.CELSIUS,
                1, false, false));
        setAttribute(new NumericAttribute(
                "scrubber_temp", AttributeClass.TEMPERATURE,
                TemperatureUnit.CELSIUS,
                TemperatureUnit.CELSIUS,
                1, false, false));
        setAttribute(new NumericAttribute(
                "negative_temp_coefficient_corr", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "correlation_wheel_temp_corr", AttributeClass.TEMPERATURE,
                TemperatureUnit.CELSIUS,
                TemperatureUnit.CELSIUS,
                1, false, true));
        setAttribute(new NumericAttribute(
                "scrubber_temp_corr", AttributeClass.TEMPERATURE,
                TemperatureUnit.CELSIUS,
                TemperatureUnit.CELSIUS,
                1, false, true));
        setAttribute(new NumericAttribute(
                "sample_press_corr", AttributeClass.PRESSURE,
                PressureUnit.KPA,
                PressureUnit.KPA,
                2, false, true));
        setAttribute(new NumericAttribute(
                "pump_press_corr", AttributeClass.PRESSURE,
                PressureUnit.KPA,
                PressureUnit.KPA,
                2, false, true));
        setAttribute(new NumericAttribute(
                "sample_flow_corr", AttributeClass.FLOW,
                LiterFlowUnit.ML_PER_MINUTE,
                LiterFlowUnit.ML_PER_MINUTE,
                1, false, true));
        setAttribute(new NumericAttribute(
                "host_calc_measure_ref", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, false));
        
        // 第二组参数（U16类型）- 13个参数，与updateU16Attributes顺序一致
        setAttribute(new NumericAttribute(
                "voltage_12v", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                1, false, false));
        setAttribute(new NumericAttribute(
                "voltage_15v", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                1, false, false));
        setAttribute(new NumericAttribute(
                "voltage_3v3", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                1, false, false));
        setAttribute(new NumericAttribute(
                "voltage_5v", AttributeClass.VOLTAGE,
                VoltageUnit.MILLIVOLT,
                VoltageUnit.MILLIVOLT,
                1, false, false));
        setAttribute(new NumericAttribute(
                "optical_chamber_relay_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "scrubber_relay_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "correlation_wheel_relay_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "sample_cal_relay_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "auto_zero_value_relay_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "start_dark_current_test", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "start_dark_current_param_storage", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, true));
        setAttribute(new NumericAttribute(
                "sample_cal_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, false));
        setAttribute(new TextAttribute(
                "alarm_info", AttributeClass.TEXT,
                NoConversionUnit.of(""), NoConversionUnit.of(""),
                false));
        setAttribute(new NumericAttribute(
                "fault_code", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, false, false));

        // 校准相关属性
        setAttribute(new NumericAttribute(
                "calibration_concentration", AttributeClass.CO,
                AirVolumeUnit.PPM,
                AirVolumeUnit.PPM,
                3, true, true));
        setAttribute(new NumericAttribute(
                "calibration_status", AttributeClass.TEXT,
                NoConversionUnit.of(""),
                NoConversionUnit.of(""),
                1, true, true));

        // 校准命令属性
        GasDeviceCommandAttribute commandAttr = new GasDeviceCommandAttribute("gas_device_command", AttributeClass.DISPATCH_COMMAND, new GasDeviceCommandAttribute.COCommandConfigFactory());
        commandAttr.setModbusSource(modbusSource);
        commandAttr.addDependencyAttribute((NumericAttribute) getAttrs().get("calibration_concentration"));
        setAttribute(commandAttr);

        // 添加手动状态与通用报警属性（状态优先级：手动 > 报警 > 仪器自动状态）
        addManualStatusAttributes(STATUS_PREFIX);
        addGeneralAlarmAttribute();
    }

    /**
     * 数据段配置类
     * 封装数据段的配置信息
     */
    private static class DataSegment {
        final int startAddress;  // 起始地址
        final int count;         // 寄存器数量
        final String description; // 描述信息

        DataSegment(int startAddress, int count, String description) {
            this.startAddress = startAddress;
            this.count = count;
            this.description = description;
        }
    }

    /**
     * 段数据封装类
     * 封装解析后的段数据
     */
    private static class SegmentData {
        final double[] values;    // 数值数组

        SegmentData(String segmentName, double[] values) {
            this.values = values;
        }
    }
}
