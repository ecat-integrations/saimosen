package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.Bus.BusRegistry;
import com.ecat.core.Bus.event.BusEvent;
import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.core.Device.RemovalHost;
import com.ecat.core.EcatCore;
import com.ecat.core.I18n.ResourceLoader;
import com.ecat.core.Integration.IntegrationRegistry;
import com.ecat.core.State.AttributeBase;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.StateManager;
import com.ecat.core.Task.TaskManager;
import com.ecat.integration.ModbusIntegration.ModbusIntegration;
import com.ecat.integration.ModbusIntegration.ModbusSource;
import com.ecat.integration.ModbusIntegration.Tools;
import com.serotonin.modbus4j.msg.ReadHoldingRegistersResponse;
import com.serotonin.modbus4j.msg.WriteRegisterResponse;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * SMS8220V2 颗粒物零点流量自动质控仪（SMS8220V2Device）单元测试（Modbus RTU V2.0 流量/零点质控协议）。
 *
 * <p>覆盖：属性创建、控制/状态块解析与校验、实时数据 31 寄存器解析、两段轮询读写、
 * 三类命令（零点 start/stop、流量 start/stop、紧急制动 emergency_stop）写寄存器、通讯失败故障态、
 * 启动回正（安全位不写 / 非安全位写 0x0002=0）及型号注册。
 */
public class SMS8220V2DeviceTest {

    private SMS8220V2Device device;
    private AutoCloseable mockitoCloseable;

    @Mock private ModbusSource mockModbusSource;
    @Mock private ModbusIntegration mockModbusIntegration;
    @Mock private EcatCore mockEcatCore;
    @Mock private BusRegistry mockBusRegistry;

    @Before
    public void setUp() throws Exception {
        mockitoCloseable = MockitoAnnotations.openMocks(this);
        ResourceLoader.setLoadI18nResources(false);

        device = new SMS8220V2Device(createTestEntry(false));

        when(mockModbusSource.acquire()).thenReturn("testKey");
        when(mockModbusSource.getRequestTimeoutMs()).thenReturn(2000);
        when(mockModbusSource.acquirePollingBounded(anyLong()))
                .thenReturn(CompletableFuture.completedFuture("testKey"));
        when(mockModbusIntegration.register(any(), any(RemovalHost.class))).thenReturn(mockModbusSource);

        TaskManager mockTaskManager = mock(TaskManager.class);
        when(mockEcatCore.getTaskManager()).thenReturn(mockTaskManager);

        mockBusRegistry = mock(BusRegistry.class);
        doNothing().when(mockBusRegistry).publish(any(BusEvent.class));
        when(mockEcatCore.getBusRegistry()).thenReturn(mockBusRegistry);

        IntegrationRegistry mockIntegrationRegistry = mock(IntegrationRegistry.class);
        when(mockEcatCore.getIntegrationRegistry()).thenReturn(mockIntegrationRegistry);
        when(mockIntegrationRegistry.getIntegration("integration-modbus")).thenReturn(mockModbusIntegration);

        device.load(mockEcatCore);
        setPrivateField(device, "modbusSource", mockModbusSource);
        device.init();

        when(mockEcatCore.getStateManager()).thenReturn(mock(StateManager.class));
        device.markReady();
    }

    @After
    public void tearDown() throws Exception {
        device.stop();
        SmsDeviceBase.modbusIntegration = null;
        ResourceLoader.setLoadI18nResources(true);
        mockitoCloseable.close();
    }

    private ConfigEntry createTestEntry(boolean restoreSafeOnStart) {
        Map<String, Object> config = new HashMap<>();
        config.put("name", "SMS8220V2测试设备");
        config.put("class", "air.monitor.pm.qc");
        config.put("model", SMS8220V2Device.MODEL);
        config.put("modbus_protocol", "RTU");
        config.put("restore_safe_on_start", restoreSafeOnStart);

        Map<String, Object> serialSettings = new HashMap<>();
        serialSettings.put("serial_port", "COM3");
        serialSettings.put("baudrate", "9600");
        serialSettings.put("data_bits", "8");
        serialSettings.put("stop_bits", "1");
        serialSettings.put("parity", "NONE");
        serialSettings.put("timeout", 2000);

        Map<String, Object> commSettings = new HashMap<>();
        commSettings.put("serial_settings", serialSettings);
        commSettings.put("slave_id", 1);
        config.put("comm_settings", commSettings);

        return new ConfigEntry.Builder()
                .entryId("test-entry-sms8220v2")
                .coordinate("com.ecat:integration-saimosen")
                .uniqueId("saimosen_air.monitor.pm.qc_SMS8220V2")
                .title("SMS8220V2测试设备")
                .data(config)
                .build();
    }

    private void setPrivateField(Object target, String fieldName, Object value) throws Exception {
        Field field = findField(target.getClass(), fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Field findField(Class<?> clazz, String fieldName) throws NoSuchFieldException {
        try {
            return clazz.getDeclaredField(fieldName);
        } catch (NoSuchFieldException e) {
            Class<?> superClass = clazz.getSuperclass();
            if (superClass == null) {
                throw e;
            }
            return findField(superClass, fieldName);
        }
    }

    private static ReadHoldingRegistersResponse readResponse(short[] data) {
        ReadHoldingRegistersResponse resp = mock(ReadHoldingRegistersResponse.class);
        when(resp.isException()).thenReturn(false);
        when(resp.getShortData()).thenReturn(data);
        return resp;
    }

    private static ReadHoldingRegistersResponse exceptionResponse(String message) {
        ReadHoldingRegistersResponse resp = mock(ReadHoldingRegistersResponse.class);
        when(resp.isException()).thenReturn(true);
        when(resp.getExceptionMessage()).thenReturn(message);
        return resp;
    }

    private static WriteRegisterResponse writeOkResponse() {
        WriteRegisterResponse resp = mock(WriteRegisterResponse.class);
        when(resp.isException()).thenReturn(false);
        return resp;
    }

    private double numberValue(String attrId) {
        AttributeBase<?> attr = (AttributeBase<?>) device.getAttrs().get(attrId);
        assertNotNull(attrId + " 属性应存在", attr);
        assertNotNull(attrId + " 值应存在", attr.getState().getValue());
        return ((Number) attr.getState().getValue()).doubleValue();
    }

    private String stringValue(String attrId) {
        AttributeBase<?> attr = (AttributeBase<?>) device.getAttrs().get(attrId);
        assertNotNull(attrId + " 属性应存在", attr);
        assertNotNull(attrId + " 值应存在", attr.getState().getValue());
        return String.valueOf(attr.getState().getValue());
    }

    private String displayValue(String attrId) {
        AttributeBase<?> attr = (AttributeBase<?>) device.getAttrs().get(attrId);
        assertNotNull(attrId + " 属性应存在", attr);
        return attr.getDisplayValue();
    }

    /** 构造完整实时块寄存器（31 个），字段值见各 index 注释。 */
    static short[] sampleRealtimeRegs() {
        short[] regs = new short[SMS8220V2Device.REG_REALTIME_COUNT];
        regs[SMS8220V2Device.IDX_RUNTIME_HI] = (short) 0x0001;
        regs[SMS8220V2Device.IDX_RUNTIME_LO] = (short) 0x0002; // 65538 秒
        regs[SMS8220V2Device.IDX_RELAY_1_2] = (short) 0x0100; // ch1=1, ch2=0
        regs[SMS8220V2Device.IDX_RELAY_3_4] = (short) 0x0101; // ch3=1, ch4=1
        regs[SMS8220V2Device.IDX_BALL_VALVE_1_2] = (short) 0x0100; // 主路开=1，旁路关=0
        putFloat(regs, SMS8220V2Device.IDX_CONTROL_BOARD_TEMP, 21.5f);
        putFloat(regs, SMS8220V2Device.IDX_CASE_TEMP, 22.25f);
        putFloat(regs, SMS8220V2Device.IDX_AMBIENT_TEMP, 25.0f);
        putFloat(regs, SMS8220V2Device.IDX_AMBIENT_HUMIDITY, 48.5f);
        putFloat(regs, SMS8220V2Device.IDX_AMBIENT_PRESSURE, 100.25f);
        putFloat(regs, SMS8220V2Device.IDX_WORKING_FLOW, 16.8f);
        putFloat(regs, SMS8220V2Device.IDX_STANDARD_FLOW, 16.7f);
        putFloat(regs, SMS8220V2Device.IDX_TEMPERATURE_VALUE, 20.0f);
        putFloat(regs, SMS8220V2Device.IDX_ABSOLUTE_PRESSURE, 101.3f);
        putFloat(regs, SMS8220V2Device.IDX_STANDARD_TEMP, 0.0f);
        putFloat(regs, SMS8220V2Device.IDX_STANDARD_PRESSURE, 101.325f);
        putFloat(regs, SMS8220V2Device.IDX_SLOPE, 1.0123f);
        putFloat(regs, SMS8220V2Device.IDX_INTERCEPT, -0.0045f);
        return regs;
    }

    private static void putFloat(short[] regs, int index, float value) {
        short[] words = Tools.convertFloatToBigEndianShorts(value);
        regs[index] = words[0];
        regs[index + 1] = words[1];
    }

    @Test
    public void testStart_PollsBothBlocksAndStopsCleanly() throws Exception {
        CountDownLatch round = new CountDownLatch(2);
        ReadHoldingRegistersResponse statusResp = readResponse(new short[]{1, 1, 1});
        ReadHoldingRegistersResponse realtimeResp = readResponse(sampleRealtimeRegs());
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt())).thenAnswer(inv -> {
            int addr = inv.getArgument(0);
            if (addr == SMS8220V2Device.REG_CONTROL_START) {
                round.countDown();
                return CompletableFuture.completedFuture(statusResp);
            }
            if (addr == SMS8220V2Device.REG_REALTIME_START) {
                round.countDown();
                return CompletableFuture.completedFuture(realtimeResp);
            }
            return CompletableFuture.completedFuture(exceptionResponse("unexpected block"));
        });

        device.start();
        assertTrue("启动后应立即完成一轮控制块与实时块读取", round.await(5, TimeUnit.SECONDS));
        long deadline = System.currentTimeMillis() + 2000L;
        while (device.getDeviceStatus() != DeviceStatus.MEASURE && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        device.stop();
        device.cancelManagedTasks();
        assertEquals(DeviceStatus.MEASURE, device.getDeviceStatus());
        assertEquals(16.7, numberValue("standard_flow"), 0.01);
    }

    @Test
    public void testInit_CreatesAllAttributes() {
        assertNotNull(device.getAttrs().get("zero_qc_command"));
        assertNotNull(device.getAttrs().get("flow_qc_command"));
        assertNotNull(device.getAttrs().get("emergency_stop_command"));
        assertNotNull(device.getAttrs().get("zero_qc_status"));
        assertNotNull(device.getAttrs().get("flow_qc_status"));
        assertNotNull(device.getAttrs().get("emergency_brake_status"));
        assertNotNull(device.getAttrs().get("runtime_seconds"));
        assertNotNull(device.getAttrs().get("relay_1"));
        assertNotNull(device.getAttrs().get("relay_4"));
        assertNotNull(device.getAttrs().get("main_valve_state"));
        assertNotNull(device.getAttrs().get("bypass_valve_state"));
        assertNotNull(device.getAttrs().get("working_flow"));
        assertNotNull(device.getAttrs().get("standard_flow"));
        assertNotNull(device.getAttrs().get("slope"));
        assertNotNull(device.getAttrs().get("intercept"));
        assertNotNull(device.getAttrs().get("ambient_temp"));
        assertNotNull(device.getAttrs().get("ambient_pressure"));
    }

    @Test
    public void testApplyRealtimeRegisters_ParsesAllFields() {
        assertTrue(device.applyRealtimeRegisters(sampleRealtimeRegs()));

        assertEquals(65538.0, numberValue("runtime_seconds"), 0.0001);
        assertEquals("1", stringValue("relay_1"));
        assertEquals("0", stringValue("relay_2"));
        assertEquals("1", stringValue("relay_3"));
        assertEquals("1", stringValue("relay_4"));
        assertEquals("1", stringValue("main_valve_state"));
        assertEquals("0", stringValue("bypass_valve_state"));
        assertEquals("闭合", displayValue("relay_1"));
        assertEquals("断开", displayValue("relay_2"));
        assertEquals("打开", displayValue("main_valve_state"));
        assertEquals("关闭", displayValue("bypass_valve_state"));
        assertEquals(21.5, numberValue("control_board_temp"), 0.01);
        assertEquals(22.25, numberValue("case_temp"), 0.01);
        assertEquals(25.0, numberValue("ambient_temp"), 0.01);
        assertEquals(48.5, numberValue("ambient_humidity"), 0.01);
        assertEquals(100.25, numberValue("ambient_pressure"), 0.01);
        assertEquals(16.8, numberValue("working_flow"), 0.01);
        assertEquals(16.7, numberValue("standard_flow"), 0.01);
        assertEquals(20.0, numberValue("temperature_value"), 0.01);
        assertEquals(101.3, numberValue("absolute_pressure"), 0.01);
        assertEquals(0.0, numberValue("standard_temp"), 0.01);
        assertEquals(101.325, numberValue("standard_pressure"), 0.01);
        assertEquals(1.0123, numberValue("slope"), 0.0001);
        assertEquals(-0.0045, numberValue("intercept"), 0.0001);
    }

    @Test
    public void testApplyRealtimeRegisters_RejectsInvalidValveState() {
        short[] regs = sampleRealtimeRegs();
        regs[SMS8220V2Device.IDX_BALL_VALVE_1_2] = (short) 0x0400; // 主路=4 非法
        assertFalse(device.applyRealtimeRegisters(regs));
    }

    @Test
    public void testValveStates_DisplayAbnormalAndMoving() {
        short[] regs = sampleRealtimeRegs();
        regs[SMS8220V2Device.IDX_BALL_VALVE_1_2] = (short) 0x0203; // 主路异常=2，旁路动作中=3
        assertTrue(device.applyRealtimeRegisters(regs));
        assertEquals("2", stringValue("main_valve_state"));
        assertEquals("3", stringValue("bypass_valve_state"));
        assertEquals("异常", displayValue("main_valve_state"));
        assertEquals("动作中", displayValue("bypass_valve_state"));
    }

    @Test
    public void testApplyRealtimeRegisters_RejectsInvalidRelayState() {
        short[] regs = sampleRealtimeRegs();
        regs[SMS8220V2Device.IDX_RELAY_1_2] = (short) 0x0200; // ch1=2 非法
        assertFalse(device.applyRealtimeRegisters(regs));
    }

    @Test
    public void testApplyRealtimeRegisters_RejectsShortBlock() {
        assertFalse(device.applyRealtimeRegisters(new short[10]));
        assertFalse(device.applyRealtimeRegisters(null));
    }

    @Test
    public void testApplyStatusRegisters_ParsesAndValidates() {
        assertTrue(device.applyStatusRegisters(new short[]{0, 1, 2}));
        assertEquals("0", stringValue("emergency_brake_status"));
        assertEquals("1", stringValue("zero_qc_status"));
        assertEquals("2", stringValue("flow_qc_status"));
        assertEquals("工作中", displayValue("emergency_brake_status"));
        assertEquals("成功", displayValue("zero_qc_status"));
        assertEquals("失败", displayValue("flow_qc_status"));
    }

    @Test
    public void testApplyStatusRegisters_RejectsOutOfRangeValue() {
        assertFalse(device.applyStatusRegisters(new short[]{0, 3, 1}));
        assertFalse(device.applyStatusRegisters(new short[]{0, 1}));
        assertFalse(device.applyStatusRegisters(null));
    }

    @Test
    public void testReadAndUpdate_ReadsBothBlocksAndCommits() throws Exception {
        final short[] status = new short[]{1, 1, 1};
        final short[] realtime = sampleRealtimeRegs();
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt())).thenAnswer(inv -> {
            int addr = inv.getArgument(0);
            int count = inv.getArgument(1);
            if (addr == SMS8220V2Device.REG_CONTROL_START && count == SMS8220V2Device.REG_CONTROL_COUNT) {
                return CompletableFuture.completedFuture(readResponse(status));
            }
            if (addr == SMS8220V2Device.REG_REALTIME_START && count == SMS8220V2Device.REG_REALTIME_COUNT) {
                return CompletableFuture.completedFuture(readResponse(realtime));
            }
            return CompletableFuture.completedFuture(exceptionResponse("unexpected block"));
        });

        assertTrue(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        verify(mockModbusSource).readHoldingRegisters(SMS8220V2Device.REG_CONTROL_START, SMS8220V2Device.REG_CONTROL_COUNT);
        verify(mockModbusSource).readHoldingRegisters(SMS8220V2Device.REG_REALTIME_START, SMS8220V2Device.REG_REALTIME_COUNT);
        assertEquals(DeviceStatus.MEASURE, device.getDeviceStatus());
        assertEquals(16.7, numberValue("standard_flow"), 0.01);
        assertEquals("1", stringValue("zero_qc_status"));
        AttributeBase<?> flowAttr = (AttributeBase<?>) device.getAttrs().get("standard_flow");
        assertFalse(flowAttr.getState().getStatuses().contains(AttributeStatus.MALFUNCTION));
        for (String cmdId : new String[]{"zero_qc_command", "flow_qc_command", "emergency_stop_command"}) {
            AttributeBase<?> cmdAttr = (AttributeBase<?>) device.getAttrs().get(cmdId);
            assertNotNull(cmdId + " 轮询成功后应有状态", cmdAttr.getState());
            assertEquals(cmdId + " 轮询成功应刷新为 NORMAL", AttributeStatus.NORMAL, cmdAttr.getState().getStatus());
            assertNotNull(cmdId + " 轮询成功应刷新更新时间", cmdAttr.getState().getLastUpdated());
        }
    }

    @Test
    public void testReadAndUpdate_ControlReadFailure_MarksAllMalfunction() throws Exception {
        ReadHoldingRegistersResponse timeoutResp = exceptionResponse("timeout");
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(timeoutResp));

        assertFalse(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        assertEquals(DeviceStatus.ALARM, device.getDeviceStatus());
        AttributeBase<?> flowAttr = (AttributeBase<?>) device.getAttrs().get("standard_flow");
        assertTrue(flowAttr.getState().getStatuses().contains(AttributeStatus.MALFUNCTION));
        // 命令属性不参与测量故障标记：通讯失败时不得被置为运行不良
        for (String cmdId : new String[]{"zero_qc_command", "flow_qc_command", "emergency_stop_command"}) {
            AttributeBase<?> cmdAttr = (AttributeBase<?>) device.getAttrs().get(cmdId);
            assertTrue(cmdId + " 通讯失败不得置 MALFUNCTION",
                    cmdAttr.getState() == null || cmdAttr.getState().getStatus() != AttributeStatus.MALFUNCTION);
        }
        verify(mockModbusSource, never()).readHoldingRegisters(SMS8220V2Device.REG_REALTIME_START, SMS8220V2Device.REG_REALTIME_COUNT);
    }

    @Test
    public void testReadAndUpdate_RealtimeReadFailure_MarksAllMalfunction() throws Exception {
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt())).thenAnswer(inv -> {
            int addr = inv.getArgument(0);
            if (addr == SMS8220V2Device.REG_CONTROL_START) {
                return CompletableFuture.completedFuture(readResponse(new short[]{1, 1, 1}));
            }
            return CompletableFuture.completedFuture(exceptionResponse("data timeout"));
        });

        assertFalse(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        assertEquals(DeviceStatus.ALARM, device.getDeviceStatus());
        AttributeBase<?> flowAttr = (AttributeBase<?>) device.getAttrs().get("standard_flow");
        assertTrue(flowAttr.getState().getStatuses().contains(AttributeStatus.MALFUNCTION));
    }

    @Test
    public void testReadAndUpdate_NullResponseMarksAllMalfunction() throws Exception {
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(null));
        assertFalse(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        assertEquals(DeviceStatus.ALARM, device.getDeviceStatus());
    }

    @Test
    public void testZeroQcCommands_WriteExpectedRegisterAndValue() throws Exception {
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        SMS8220V2QcCommandAttribute zeroCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("zero_qc_command");
        assertTrue(zeroCmd.sendCommand(SMS8220V2Device.CMD_START).get(3, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_ZERO_QC, 0);

        assertTrue(zeroCmd.sendCommand(SMS8220V2Device.CMD_STOP).get(3, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_ZERO_QC, 1);
    }

    @Test
    public void testFlowQcCommands_WriteExpectedRegisterAndValue() throws Exception {
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        SMS8220V2QcCommandAttribute flowCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("flow_qc_command");
        assertTrue(flowCmd.sendCommand(SMS8220V2Device.CMD_START).get(3, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_FLOW_QC, 0);

        assertTrue(flowCmd.sendCommand(SMS8220V2Device.CMD_STOP).get(3, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_FLOW_QC, 1);
    }

    @Test
    public void testEmergencyStopCommand_WritesZeroToBrakeRegister() throws Exception {
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        SMS8220V2QcCommandAttribute brakeCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("emergency_stop_command");
        assertTrue(brakeCmd.sendCommand(SMS8220V2Device.CMD_EMERGENCY_STOP).get(3, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_EMERGENCY_BRAKE, 0);
    }

    @Test
    public void testCommand_WriteExceptionReturnsFalse() throws Exception {
        WriteRegisterResponse bad = mock(WriteRegisterResponse.class);
        when(bad.isException()).thenReturn(true);
        when(bad.getExceptionMessage()).thenReturn("illegal data value");
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(bad));

        SMS8220V2QcCommandAttribute zeroCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("zero_qc_command");
        assertFalse(zeroCmd.sendCommand(SMS8220V2Device.CMD_START).get(3, TimeUnit.SECONDS));
    }

    @Test
    public void testCommand_UnknownOrInvalidCommandRejectedWithoutIo() throws Exception {
        SMS8220V2QcCommandAttribute zeroCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("zero_qc_command");
        assertFalse(zeroCmd.sendCommand("BOGUS").get(1, TimeUnit.SECONDS));
        verify(mockModbusSource, never()).writeRegister(anyInt(), anyInt());
    }

    @Test
    public void testRestoreSafe_UnsafeValveWritesEmergencyBrake() throws Exception {
        short[] unsafe = sampleRealtimeRegs();
        unsafe[SMS8220V2Device.IDX_BALL_VALVE_1_2] = (short) 0x0001; // 主路关=0，旁路开=1
        ReadHoldingRegistersResponse unsafeResp = readResponse(unsafe);
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(unsafeResp));
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        assertTrue(device.restoreSafeInTransaction(mockModbusSource).get(2, TimeUnit.SECONDS));
        verify(mockModbusSource).readHoldingRegisters(SMS8220V2Device.REG_REALTIME_START, SMS8220V2Device.REG_REALTIME_COUNT);
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_EMERGENCY_BRAKE, 0);
    }

    @Test
    public void testRestoreSafe_SafeValveDoesNotWrite() throws Exception {
        ReadHoldingRegistersResponse safeResp = readResponse(sampleRealtimeRegs());
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(safeResp));

        assertTrue(device.restoreSafeInTransaction(mockModbusSource).get(2, TimeUnit.SECONDS));
        verify(mockModbusSource, never()).writeRegister(anyInt(), anyInt());
    }

    @Test
    public void testRestoreSafe_AbnormalValveTriggersBrake() throws Exception {
        short[] abnormal = sampleRealtimeRegs();
        abnormal[SMS8220V2Device.IDX_BALL_VALVE_1_2] = (short) 0x0201; // 主路异常=2，旁路开=1
        ReadHoldingRegistersResponse abnormalResp = readResponse(abnormal);
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(abnormalResp));
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        assertTrue(device.restoreSafeInTransaction(mockModbusSource).get(2, TimeUnit.SECONDS));
        verify(mockModbusSource).writeRegister(SMS8220V2Device.REG_EMERGENCY_BRAKE, 0);
    }

    @Test
    public void testCommandSuccess_RestoresNormalStatusFromMalfunction() throws Exception {
        WriteRegisterResponse ok = writeOkResponse();
        when(mockModbusSource.writeRegister(anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(ok));

        SMS8220V2QcCommandAttribute zeroCmd =
                (SMS8220V2QcCommandAttribute) device.getAttrs().get("zero_qc_command");
        zeroCmd.setStatus(AttributeStatus.MALFUNCTION);
        assertEquals(AttributeStatus.MALFUNCTION, zeroCmd.getState().getStatus());

        assertTrue(zeroCmd.sendCommand(SMS8220V2Device.CMD_START).get(3, TimeUnit.SECONDS));
        assertEquals("命令成功后命令属性应恢复 NORMAL，而不是停留在运行不良",
                AttributeStatus.NORMAL, zeroCmd.getState().getStatus());
    }

    @Test
    public void testReadAndUpdate_FailureKeepsCommandNormalFromPreviousSuccess() throws Exception {
        ReadHoldingRegistersResponse statusResp = readResponse(new short[]{1, 1, 1});
        ReadHoldingRegistersResponse realtimeResp = readResponse(sampleRealtimeRegs());
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when(mockModbusSource.readHoldingRegisters(anyInt(), anyInt())).thenAnswer(inv -> {
            int n = calls.incrementAndGet();
            if (n <= 2) {
                int addr = inv.getArgument(0);
                return CompletableFuture.completedFuture(addr == SMS8220V2Device.REG_CONTROL_START ? statusResp : realtimeResp);
            }
            return CompletableFuture.completedFuture(exceptionResponse("comm lost"));
        });

        assertTrue(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        assertFalse(device.readAndUpdate(mockModbusSource).get(2, TimeUnit.SECONDS));
        assertEquals(DeviceStatus.ALARM, device.getDeviceStatus());
        for (String cmdId : new String[]{"zero_qc_command", "flow_qc_command", "emergency_stop_command"}) {
            AttributeBase<?> cmdAttr = (AttributeBase<?>) device.getAttrs().get(cmdId);
            assertNotNull(cmdAttr.getState());
            assertEquals(cmdId + " 失败轮询不得把命令属性改为运行不良",
                    AttributeStatus.NORMAL, cmdAttr.getState().getStatus());
        }
        AttributeBase<?> flowAttr = (AttributeBase<?>) device.getAttrs().get("standard_flow");
        assertTrue(flowAttr.getState().getStatuses().contains(AttributeStatus.MALFUNCTION));
    }

    @Test
    public void testI18nDisplayNamesAndCommandOptions() throws Exception {
        ResourceLoader.setLoadI18nResources(false);
        try {
            SMS8220V2Device fresh = new SMS8220V2Device(createTestEntry(false));
            fresh.load(mockEcatCore);
            setPrivateField(fresh, "modbusSource", mockModbusSource);
            fresh.init();

            assertEquals("零点质控命令", ((AttributeBase<?>) fresh.getAttrs().get("zero_qc_command")).getDisplayName());
            assertEquals("流量质控命令", ((AttributeBase<?>) fresh.getAttrs().get("flow_qc_command")).getDisplayName());
            assertEquals("紧急制动命令", ((AttributeBase<?>) fresh.getAttrs().get("emergency_stop_command")).getDisplayName());
            assertEquals("标况流量", ((AttributeBase<?>) fresh.getAttrs().get("standard_flow")).getDisplayName());

            SMS8220V2QcCommandAttribute zeroCmd = (SMS8220V2QcCommandAttribute) fresh.getAttrs().get("zero_qc_command");
            Map<String, String> options = zeroCmd.getOptionDict();
            assertEquals("开始零点质控", options.get(SMS8220V2Device.CMD_START));
            assertEquals("关闭零点质控", options.get(SMS8220V2Device.CMD_STOP));
            SMS8220V2QcCommandAttribute brakeCmd =
                    (SMS8220V2QcCommandAttribute) fresh.getAttrs().get("emergency_stop_command");
            assertEquals("紧急制动", brakeCmd.getOptionDict().get(SMS8220V2Device.CMD_EMERGENCY_STOP));

            Map<String, String> relayOptions =
                    ((com.ecat.core.State.StringSelectAttribute) fresh.getAttrs().get("relay_1")).getOptionDict();
            assertEquals("断开", relayOptions.get("0"));
            assertEquals("闭合", relayOptions.get("1"));
            Map<String, String> valveOptions =
                    ((com.ecat.core.State.StringSelectAttribute) fresh.getAttrs().get("main_valve_state")).getOptionDict();
            assertEquals("关闭", valveOptions.get("0"));
            assertEquals("打开", valveOptions.get("1"));
            assertEquals("异常", valveOptions.get("2"));
            assertEquals("动作中", valveOptions.get("3"));
            Map<String, String> statusOptions =
                    ((com.ecat.core.State.StringSelectAttribute) fresh.getAttrs().get("zero_qc_status")).getOptionDict();
            assertEquals("工作中", statusOptions.get("0"));
            assertEquals("成功", statusOptions.get("1"));
            assertEquals("失败", statusOptions.get("2"));
        } finally {
            ResourceLoader.setLoadI18nResources(true);
        }
    }

    @Test
    public void testModelRegisteredForPmQcClass() {
        assertEquals(SaimosenIntegration.Protocol.MODBUS.name(),
                SaimosenIntegration.getProtocolByMode(SMS8220V2Device.MODEL));
        Map<String, String> models = SaimosenIntegration.classToModelMap("air.monitor.pm.qc");
        assertTrue(models.containsKey(SMS8220V2Device.MODEL));
        assertEquals(1, SaimosenIntegration.defaultModbusSlaveId("air.monitor.pm.qc"));
    }
}
