package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.Bus.BusRegistry;
import com.ecat.core.Bus.event.BusEvent;
import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.core.Device.RemovalHost;
import com.ecat.core.EcatCore;
import com.ecat.core.I18n.ResourceLoader;
import com.ecat.core.State.AQAttribute;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.BinaryAttribute;
import com.ecat.core.State.NumericAttribute;
import com.ecat.core.State.StringSelectAttribute;
import com.ecat.core.State.TextAttribute;
import com.ecat.core.Task.TaskManager;
import com.ecat.core.Utils.TestTools;
import com.ecat.integration.SerialIntegration.SerialIntegration;
import com.ecat.integration.SerialIntegration.SerialSource;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlerStrategy;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlingContext;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

/**
 * Unit tests for SMS8700BetaDevice class.
 *
 * <p>覆盖：属性创建、轮询启停/释放、四类命令响应解析（实时浓度/仪器状态/仪器设置/报警）、
 * 协议版本分支（V251110 / V2.1）、状态优先级、采集间隔配置与国际化显示名。
 *
 * @author coffee
 */
public class SMS8700BetaDeviceTest {

    private SMS8700BetaDevice device;
    private AutoCloseable mockitoCloseable;

    @Mock
    private SerialSource mockSerialSource;

    @Mock
    private EcatCore mockEcatCore;

    @Mock
    private SerialIntegration mockSerialIntegration;

    @Mock
    private ByteResponseHandlingContext<byte[]> context;

    private ByteArrayOutputStream realReceiveBuffer;

    @Mock
    private ByteResponseHandlerStrategy<byte[]> mockResponseHandlerStrategy;

    @Mock
    private BusRegistry mockBusRegistry;

    @Before
    public void setUp() throws Exception {
        mockitoCloseable = MockitoAnnotations.openMocks(this);

        // 设置ResourceLoader仅加载strings.json，不加载i18n目录资源
        ResourceLoader.setLoadI18nResources(false);

        // 初始化基础配置
        Map<String, Object> data = new HashMap<>();
        ConfigEntry entry = new ConfigEntry.Builder()
            .entryId("test-entry-sms8700beta")
            .coordinate("com.ecat:integration-saimosen")
            .uniqueId("SMS8700BetaTestDevice")
            .data(data)
            .build();
        device = new SMS8700BetaDevice(entry);

        setPrivateField(device, "core", mockEcatCore);
        setPrivateField(device, "serialSource", mockSerialSource);
        setPrivateField(device, "serialIntegration", mockSerialIntegration);
        when(mockSerialIntegration.register(any(), any(RemovalHost.class))).thenReturn(mockSerialSource);
        when(mockSerialSource.getPortName()).thenReturn("/dev/ttyUSB0");   // 域自持周期链链名：mock 默认 null 须补
        when(mockSerialSource.getTimeout()).thenReturn(500);
        setPrivateField(device, "responseHandlerStrategy", mockResponseHandlerStrategy);

        TaskManager mockTaskManager = mock(TaskManager.class);
        when(mockEcatCore.getTaskManager()).thenReturn(mockTaskManager);

        // 默认不通过 handleResponse 驱动 processResponse（避免 ctx.receiveBuffer 未初始化导致 NPE）
        // 需要测试 processResponse 的用例会直接调用 invokePrivateMethod(device, "processResponse", context)
        when(mockResponseHandlerStrategy.handleResponse(any())).thenReturn(CompletableFuture.completedFuture(true));

        mockBusRegistry = mock(BusRegistry.class);
        doNothing().when(mockBusRegistry).publish(any(BusEvent.class));
        when(mockEcatCore.getBusRegistry()).thenReturn(mockBusRegistry);

        realReceiveBuffer = new ByteArrayOutputStream();
        when(context.getReceiveBuffer()).thenReturn(realReceiveBuffer);
    }

    @After
    public void tearDown() throws Exception {
        // 恢复ResourceLoader的设置，启用i18n资源加载
        ResourceLoader.setLoadI18nResources(true);
        // 重置串口 base 的静态 integration 引用，防止 mock 泄漏影响其他测试类
        SerialDeviceBase.serialIntegration = null;
        mockitoCloseable.close();
    }

    // 反射辅助方法
    private void setPrivateField(Object target, String fieldName, Object value) throws Exception {
        Field field = findField(target.getClass(), fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private Object getPrivateField(Object target, String fieldName) throws Exception {
        Field field = findField(target.getClass(), fieldName);
        field.setAccessible(true);
        return field.get(target);
    }

    /**
     * 设置 ByteResponseHandlingContext 的 receiveBuffer 内容
     */
    private void setupContextReceiveBuffer(ByteResponseHandlingContext<byte[]> context, String data) throws Exception {
        realReceiveBuffer.reset();
        realReceiveBuffer.write(data.getBytes());
    }

    private Field findField(Class<?> clazz, String fieldName) throws NoSuchFieldException {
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

    private Object invokePrivateMethod(Object target, String methodName, Object... args) throws Exception {
        if (target == null) {
            throw new IllegalArgumentException("Target object cannot be null");
        }

        Class<?>[] parameterTypes = new Class[args.length];
        for (int i = 0; i < args.length; i++) {
            if (args[i] != null) {
                parameterTypes[i] = args[i].getClass();
            } else {
                // 对于null参数，需要尝试常见类型或查看方法签名
                parameterTypes[i] = Object.class;
            }
        }

        Method method = findMethod(target.getClass(), methodName, parameterTypes);
        if (method == null) {
            throw new NoSuchMethodException("Method '" + methodName + "' not found in " + target.getClass().getName());
        }
        method.setAccessible(true);

        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            String msg = cause != null && cause.getMessage() != null
                    ? cause.getMessage()
                    : (cause != null ? cause.getClass().getSimpleName() : "unknown");
            throw new RuntimeException("Method invocation failed for '" + methodName + "': " + msg, cause);
        }
    }

    private Method findMethod(Class<?> clazz, String methodName, Class<?>... parameterTypes) throws NoSuchMethodException {
        try {
            // 先尝试精确匹配（最快）
            return clazz.getDeclaredMethod(methodName, parameterTypes);
        } catch (NoSuchMethodException ignored) {
            // Mockito mock/代理对象会导致运行时参数类型为子类，这里做“可赋值”匹配
            for (Method m : clazz.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length != parameterTypes.length) {
                    continue;
                }
                boolean match = true;
                for (int i = 0; i < params.length; i++) {
                    if (parameterTypes[i] == Object.class) {
                        continue; // null 参数，放宽匹配
                    }
                    if (!params[i].isAssignableFrom(parameterTypes[i])) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    return m;
                }
            }

            Class<?> superClass = clazz.getSuperclass();
            if (superClass == null) {
                throw new NoSuchMethodException("Method '" + methodName + "' not found in " + clazz.getName() + " or its superclasses");
            }
            return findMethod(superClass, methodName, parameterTypes);
        }
    }

    private void initDevice() throws Exception {
        // 设置静态的serialIntegration字段
        Field staticSerialIntegrationField = findField(device.getClass(), "serialIntegration");
        staticSerialIntegrationField.setAccessible(true);
        staticSerialIntegrationField.set(null, mockSerialIntegration);

        // 设置core字段
        Field coreField = findField(device.getClass(), "core");
        coreField.setAccessible(true);
        coreField.set(device, mockEcatCore);

        // 设置serialInfo字段为null，让init()方法处理
        Field serialInfoField = findField(device.getClass(), "serialInfo");
        serialInfoField.setAccessible(true);
        serialInfoField.set(device, null);

        // Mock serialIntegration.register()方法返回我们的mockSerialSource
        when(mockSerialIntegration.register(any(), any(RemovalHost.class))).thenReturn(mockSerialSource);

        device.init();

        // 重新设置responseHandlerStrategy为我们的mock
        Field responseHandlerField = findField(device.getClass(), "responseHandlerStrategy");
        responseHandlerField.setAccessible(true);
        responseHandlerField.set(device, mockResponseHandlerStrategy);

        // 硬门禁：生产中 processResponse 只会在设备启动（phase≥READY）后执行
        device.markReady();
    }

    /** 使用 firmware_version: V2.1 的配置创建并初始化设备，用于 V2.1 协议测试 */
    private void initDeviceV2_1() throws Exception {
        Map<String, Object> dataV21 = new HashMap<>();
        dataV21.put("firmware_version", "V2.1");
        ConfigEntry entryV21 = new ConfigEntry.Builder()
            .entryId("test-entry-sms8700beta-v21")
            .coordinate("com.ecat:integration-saimosen")
            .uniqueId("SMS8700BetaTestDeviceV21")
            .data(dataV21)
            .build();
        device = new SMS8700BetaDevice(entryV21);

        setPrivateField(device, "core", mockEcatCore);
        setPrivateField(device, "serialSource", mockSerialSource);
        setPrivateField(device, "serialIntegration", mockSerialIntegration);
        setPrivateField(device, "responseHandlerStrategy", mockResponseHandlerStrategy);

        TaskManager mockTaskManager = mock(TaskManager.class);
        when(mockEcatCore.getTaskManager()).thenReturn(mockTaskManager);
        when(mockResponseHandlerStrategy.handleResponse(any())).thenReturn(CompletableFuture.completedFuture(true));
        when(mockEcatCore.getBusRegistry()).thenReturn(mockBusRegistry);

        Field staticSerialIntegrationField = findField(device.getClass(), "serialIntegration");
        staticSerialIntegrationField.setAccessible(true);
        staticSerialIntegrationField.set(null, mockSerialIntegration);
        Field coreField = findField(device.getClass(), "core");
        coreField.setAccessible(true);
        coreField.set(device, mockEcatCore);
        Field serialInfoField = findField(device.getClass(), "serialInfo");
        serialInfoField.setAccessible(true);
        serialInfoField.set(device, null);
        when(mockSerialIntegration.register(any(), any(RemovalHost.class))).thenReturn(mockSerialSource);

        device.init();

        Field responseHandlerField = findField(device.getClass(), "responseHandlerStrategy");
        responseHandlerField.setAccessible(true);
        responseHandlerField.set(device, mockResponseHandlerStrategy);

        // processResponse -> parseStatusResponse/parseSettingsResponse 会读 deviceStatus，先给一个非空值
        setPrivateField(device, "deviceStatus", DeviceStatus.NORMAL);

        device.markReady();
    }

    @Test
    public void testInit_CreatesCorrectAttributes() throws Exception {
        // 执行初始化
        device.init();

        // 验证核心属性是否创建
        assertNotNull(device.getAttrs().get("pm"));
        assertNotNull(device.getAttrs().get("pm_standard"));
        assertNotNull(device.getAttrs().get("pm_actual"));
        assertNotNull(device.getAttrs().get("general_alarm"));
        assertNotNull(device.getAttrs().get("alarm_info"));

        // 验证属性类型正确
        assertTrue(device.getAttrs().get("pm") instanceof AQAttribute);
        assertTrue(device.getAttrs().get("pm_standard") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("pm_actual") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("general_alarm") instanceof BinaryAttribute);
        assertTrue(device.getAttrs().get("alarm_info") instanceof TextAttribute);
    }

    @Test
    public void testStart_SchedulesReadTasks() throws Exception {
        // 句柄不经设备持有（SDK 内绑 onRemove）：以 round 入口探针证轮询已注册运行
        CountDownLatch firstRound = pollingRoundProbe(1);
        device.start();
        assertTrue("start 后首轮轮询必须发起（探针=submitTransaction 提交点）",
                firstRound.await(8, TimeUnit.SECONDS));
    }

    @Test
    public void testStop_CancelsScheduledTasks() throws Exception {
        CountDownLatch firstRound = pollingRoundProbe(1);
        // 单测注入短轮询周期（生产默认 5s）：负向窗 300ms ≥ 2 拍×150ms，cancel 失效可检出
        device.pollIntervalMs = 150L;
        device.start();
        assertTrue("首轮必须发起", firstRound.await(8, TimeUnit.SECONDS));

        device.stop();
        device.cancelManagedTasks();   // 框架 chokepoint 同点（IntegrationDeviceBase.stopWithManagedSweep）
        // 负向探针须换新 latch：首轮已计数，旧 latch 永真；阈值 2：容至多 1 个 stop 前在飞轮迟到入口
        CountDownLatch nextRound = pollingRoundProbe(2);

        assertFalse("stop+sweep 后不得再发起下一轮（容至多 1 个 stop 前在飞轮迟到入口，阈值 2）", nextRound.await(300, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testRelease_BindsSourceToHost() throws Exception {
        // 先走 init 助手完成 register（host 绑定事实由此产生）
        initDevice();
        when(mockSerialSource.isPortOpen()).thenReturn(true);
        CountDownLatch firstRound = pollingRoundProbe(1);
        device.pollIntervalMs = 150L;
        device.start();
        assertTrue("首轮必须发起", firstRound.await(8, TimeUnit.SECONDS));

        device.release();
        device.cancelManagedTasks();   // 框架 chokepoint 同点（IntegrationDeviceBase.onRelease 先 sweep 后 release）
        CountDownLatch nextRound = pollingRoundProbe(2);

        assertFalse("release+sweep 后不得再发起下一轮（容至多 1 个 stop 前在飞轮迟到入口，阈值 2）", nextRound.await(300, TimeUnit.MILLISECONDS));
        // 宿主收口的设备侧事实：源注册时以设备自身为 RemovalHost（closePort 绑定在 register 内）
        verify(mockSerialIntegration).register(any(), same(device));
    }

    @Test
    public void testSendCommand_ConstructsCorrectCommand() throws Exception {
        initDevice();

        // 验证依赖字段正确设置
        assertNotNull("serialSource should not be null", getPrivateField(device, "serialSource"));
        assertNotNull("responseHandlerStrategy should not be null", getPrivateField(device, "responseHandlerStrategy"));

        // 设置mock behavior
        when(mockSerialSource.asyncSendData(any(byte[].class))).thenReturn(CompletableFuture.completedFuture(true));

        // 重置responseHandlerStrategy mock，因为我们想要简单的成功响应
        reset(mockResponseHandlerStrategy);
        when(mockResponseHandlerStrategy.handleResponse(any())).thenReturn(CompletableFuture.completedFuture(true));

        // 调用sendCommand方法
        CompletableFuture<Boolean> future = (CompletableFuture<Boolean>) invokePrivateMethod(device, "sendCommand", "fpmchr$".getBytes());
        assertNotNull("Future should not be null", future);
        assertTrue("Command should be sent successfully", future.get());

        // 验证命令是否正确发送
        verify(mockSerialSource, times(1)).asyncSendData("fpmchr$".getBytes());

        // 手动调用processResponse来模拟数据更新
        ByteResponseHandlingContext<byte[]> mockContext = new ByteResponseHandlingContext<>("fpmchr$".getBytes());
        mockContext.getReceiveBuffer().write("PM=---,113.7ug/m3,12C0$\r\n".getBytes());
        invokePrivateMethod(device, "processResponse", mockContext);

        // 验证PM属性是否更新
        AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");
        assertNotNull(pmAttr);
        assertEquals(113.7, ((Number) pmAttr.getState().getValue()).doubleValue(), 0.01);

        // 验证实际浓度属性是否更新
        NumericAttribute pmActualAttr = (NumericAttribute) device.getAttrs().get("pm_actual");
        assertNotNull(pmActualAttr);
        assertEquals(113.7, ((Number) pmActualAttr.getState().getValue()).doubleValue(), 0.01);
    }

    @Test
    public void testProcessResponse_HandlesRealData() throws Exception {
        initDevice();

        setupContextReceiveBuffer(context, "PM=---,113.7ug/m3,12C0$\r\n");
        when(context.getNewValue()).thenReturn("fpmchr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");
        assertNotNull(pmAttr);
        assertEquals(113.7, ((Number) pmAttr.getState().getValue()).doubleValue(), 0.01);
    }

    /**
     * 真实帧单位变体：大小写不敏感（UG/M3 等）均按 μg/m³ 解析；真实浓度须驱动 pm（ADM 实时浓度）。
     * （µ/μ/³ 的 Unicode 归一在设备侧完成，测试帧用 ASCII 变体避免 JVM 字节解码差异。）
     */
    @Test
    public void testProcessResponse_RealDataToleratesUnitVariants() throws Exception {
        initDevice();

        setupContextReceiveBuffer(context, "PM=35.6UG/M3,35.7Ug/M3,12C0$\r\n");
        when(context.getNewValue()).thenReturn("fpmchr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        NumericAttribute standardAttr = (NumericAttribute) device.getAttrs().get("pm_standard");
        assertNotNull(standardAttr.getState());
        assertEquals(35.6, ((Number) standardAttr.getState().getValue()).doubleValue(), 0.01);
        AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");
        assertNotNull(pmAttr.getState());
        assertEquals(35.7, ((Number) pmAttr.getState().getValue()).doubleValue(), 0.01);
    }

    /** mg/m3 单位按 ×1000 换算为 μg/m³，避免单位变体导致静默丢数。 */
    @Test
    public void testProcessResponse_RealDataConvertsMgUnit() throws Exception {
        initDevice();

        setupContextReceiveBuffer(context, "PM=---,0.1137mg/m3,12C0$\r\n");
        when(context.getNewValue()).thenReturn("fpmchr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");
        assertNotNull(pmAttr.getState());
        assertEquals(113.7, ((Number) pmAttr.getState().getValue()).doubleValue(), 0.0001);
    }

    /** 帧形态合法但浓度字段不可用：记 WARN、不更新属性、轮询不判失败。 */
    @Test
    public void testProcessResponse_RealDataUnparseableValueSkipsUpdate() throws Exception {
        initDevice();

        setupContextReceiveBuffer(context, "PM=abc,xyz,12C0$\r\n");
        when(context.getNewValue()).thenReturn("fpmchr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue("帧形态合法（PM=...$）仍应判轮询成功，仅值不可用", result);
        assertNull("不可解析的标况浓度不得更新", device.getAttrs().get("pm_standard").getState());
        assertNull("不可解析的实际浓度不得更新 pm", device.getAttrs().get("pm").getState());
    }

    @Test
    public void testProcessResponse_HandlesStatusData() throws Exception {
        initDevice();

        // 构造状态响应数据（32个元素：站点地址+颗粒物类型+29个状态参数）
        setupContextReceiveBuffer(context, "[220554,PM10,117.3,---,2432.3,101.9,15.55,---,---,---,---,35.3,17.2,17.7,16.71,30.1,2,"
                + "9187.0,9045.0,---,---,348,00,---,---,---,---,---,983.9,40,17.9,101.8$\r\n");
        when(context.getNewValue()).thenReturn("fpmtwc$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        NumericAttribute realtimeSignalAttr = (NumericAttribute) device.getAttrs().get("realtime_signal");
        assertNotNull(realtimeSignalAttr);
        assertEquals(117.3, ((Number) realtimeSignalAttr.getState().getValue()).doubleValue(), 0.01);
    }

    @Test
    public void testProcessResponse_HandlesSettingsData() throws Exception {
        initDevice();

        // 构造设置响应数据（58个参数）
        setupContextReceiveBuffer(context, "fpmset=-0.367 1.00000 0.108 1.00037 --- 2.000 --- 59 0.015 1.01574 --- 0.000 1.00000 "
                + "50.0 0.95299 1587 0 2 16.50 16.67 1400 --- 35 0.0 0.28092 --- --- --- --- "
                + "1.00000 0.000 SMS SMS8700Beta SMS8700BetaV1.0 0.000 1 3 14 4 2 360 1 1 0 V20235 1 ug/m3 True False 5 --- --- --- --- --- --- --- ---,35C0$\r\n");
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        NumericAttribute envPressureIntercept = (NumericAttribute) device.getAttrs().get("env_pressure_intercept");
        assertNotNull(envPressureIntercept);
        assertEquals(-0.367, ((Number) envPressureIntercept.getState().getValue()).doubleValue(), 0.001);

        TextAttribute deviceModelAttr = (TextAttribute) device.getAttrs().get("device_model");
        assertNotNull(deviceModelAttr);
        assertEquals("SMS8700Beta", deviceModelAttr.getValue());
    }

    /**
     * 现场 V1.2 固件设置帧（串口调试抓包，58 参数 + CRC）：默认配置须完整解析，
     * 包括 35 号起的扩展参数与品牌/型号/版本。
     */
    @Test
    public void testProcessResponse_SettingsData_V1_2_FieldFrame() throws Exception {
        initDevice();

        setupContextReceiveBuffer(context, "fpmset=0.0 1.0 0.0 1.0 ----- 0.0 ----- 45.0 0.0 1.0 ----- 0.0 1.0 40.0 1.0 10 0 240 16.5 16.7 1132 "
                + "----- 45.0 0.0 0.3 ----- ----- ----- ----- 1.0 0.0 SMS 8700 V1.2 0.0 0 10 6382 20 12 14 1 1 0 1 1 PM10 1 0 0 "
                + "----- ----- ----- ----- ----- ----- ----- ----- 56257$\r\n");
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue("V1.2 58 参数帧须解析成功", result);
        assertEquals(16.7, ((Number) ((NumericAttribute) device.getAttrs().get("flow_setting")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(45.0, ((Number) ((NumericAttribute) device.getAttrs().get("sampling_time")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(1132.0, ((Number) ((NumericAttribute) device.getAttrs().get("spot_quantity")).getState().getValue()).doubleValue(), 0.01);
        assertEquals("SMS", ((TextAttribute) device.getAttrs().get("device_brand")).getValue());
        assertEquals("8700", ((TextAttribute) device.getAttrs().get("device_model")).getValue());
        assertEquals("V1.2", ((TextAttribute) device.getAttrs().get("software_version")).getValue());
        assertEquals("0.0", ((TextAttribute) device.getAttrs().get("zero_point")).getValue());
        assertEquals(10.0, ((Number) ((NumericAttribute) device.getAttrs().get("low_concentration_threshold")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(6382.0, ((Number) ((NumericAttribute) device.getAttrs().get("platform_runtime")).getState().getValue()).doubleValue(), 0.01);
        assertEquals("0", ((TextAttribute) device.getAttrs().get("filter_quantity")).getValue());
    }

    /**
     * 同一现场设置帧在 firmware_version=V2.1 误配下仍须完整解析扩展参数——
     * 扩展参数按实际返回段数解析，不依赖版本配置。
     */
    @Test
    public void testProcessResponse_SettingsData_FieldFrame_V2_1MisconfigStillParsesExtended() throws Exception {
        initDeviceV2_1();

        setupContextReceiveBuffer(context, "fpmset=0.0 1.0 0.0 1.0 ----- 0.0 ----- 45.0 0.0 1.0 ----- 0.0 1.0 40.0 1.0 10 0 240 16.5 16.7 1132 "
                + "----- 45.0 0.0 0.3 ----- ----- ----- ----- 1.0 0.0 SMS 8700 V1.2 0.0 0 10 6382 20 12 14 1 1 0 1 1 PM10 1 0 0 "
                + "----- ----- ----- ----- ----- ----- ----- ----- 56257$\r\n");
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue("V2.1 误配下 58 参数帧仍须解析成功", result);
        assertEquals("扩展参数须按实际段数解析（不依赖版本配置）", 6382.0,
                ((Number) ((NumericAttribute) device.getAttrs().get("platform_runtime")).getState().getValue()).doubleValue(), 0.01);
        assertEquals("0", ((TextAttribute) device.getAttrs().get("filter_quantity")).getValue());
        assertEquals("V1.2", ((TextAttribute) device.getAttrs().get("software_version")).getValue());
    }

    /** 现场 V1.2 状态帧（36 段）在 firmware_version=V2.1 误配下扩展三项仍按段数解析。 */
    @Test
    public void testProcessResponse_StatusData_FieldFrame_V2_1MisconfigParsesExtended() throws Exception {
        initDeviceV2_1();

        setupContextReceiveBuffer(context, "0,PM10,0.0,-----,11940.1,102.9,0.0,-48.7,15.5,-----,-----,40.0,13.5,14.1,0.0,17.5,O,0,0,"
                + "-----,-----,1135,0000,-----,-----,-----,-----,0.00,-----,17.5,102.9,,2,0.000000,0.000000,64897$\r\n");
        when(context.getNewValue()).thenReturn("fpmtwc$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        assertEquals(17.5, ((Number) ((NumericAttribute) device.getAttrs().get("average_temp")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(102.9, ((Number) ((NumericAttribute) device.getAttrs().get("average_pressure")).getState().getValue()).doubleValue(), 0.01);
    }

    // ========== firmware_version V2.1 协议版本单元测试 ==========

    @Test
    public void testProtocolVersion_FromConfig_V2_1() {
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V2_1, SMS8700BetaDevice.ProtocolVersion.fromConfig("V2.1"));
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V2_1, SMS8700BetaDevice.ProtocolVersion.fromConfig("V2_1"));
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V2_1, SMS8700BetaDevice.ProtocolVersion.fromConfig("  V2.1  "));
        assertEquals(26, SMS8700BetaDevice.ProtocolVersion.V2_1.getStatusParamCount());
        assertEquals(34, SMS8700BetaDevice.ProtocolVersion.V2_1.getSettingsParamCount());
        assertEquals(28, SMS8700BetaDevice.ProtocolVersion.V2_1.getStatusMinParts());
    }

    @Test
    public void testProtocolVersion_FromConfig_DefaultAndV251110() {
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V251110, SMS8700BetaDevice.ProtocolVersion.fromConfig(null));
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V251110, SMS8700BetaDevice.ProtocolVersion.fromConfig(""));
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V251110, SMS8700BetaDevice.ProtocolVersion.fromConfig("V251110"));
        assertEquals(31, SMS8700BetaDevice.ProtocolVersion.V251110.getStatusMinParts());
        assertEquals(58, SMS8700BetaDevice.ProtocolVersion.V251110.getSettingsParamCount());
    }

    @Test
    public void testInit_WithFirmwareVersionV2_1_UsesV2_1Protocol() throws Exception {
        initDeviceV2_1();
        SMS8700BetaDevice.ProtocolVersion version = (SMS8700BetaDevice.ProtocolVersion) getPrivateField(device, "protocolVersion");
        assertNotNull(version);
        assertEquals(SMS8700BetaDevice.ProtocolVersion.V2_1, version);
    }

    @Test
    public void testProcessResponse_StatusData_V2_1_26Params() throws Exception {
        initDeviceV2_1();

        // V2.1：28 段 = [站点, 类型] + 26 个状态参数（无 S4、平均温度、平均压力）
        setupContextReceiveBuffer(context, "[220554,PM10,117.3,---,2432.3,101.9,15.55,---,---,---,---,35.3,17.2,17.7,16.71,30.1,2,"
                + "9187.0,9045.0,---,---,348,00,---,---,---,---,983.9$\r\n");
        when(context.getNewValue()).thenReturn("fpmtwc$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        NumericAttribute realtimeSignalAttr = (NumericAttribute) device.getAttrs().get("realtime_signal");
        assertNotNull(realtimeSignalAttr);
        assertEquals(117.3, ((Number) realtimeSignalAttr.getState().getValue()).doubleValue(), 0.01);
        NumericAttribute flowTotalAttr = (NumericAttribute) device.getAttrs().get("flow_total");
        assertNotNull(flowTotalAttr);
        assertEquals(983.9, ((Number) flowTotalAttr.getState().getValue()).doubleValue(), 0.01);
    }

    /**
     * 使用实际 V2.1 串口调试数据验证仪器状态解析（收←◆230944,PM2.5,...983.8$）
     */
    @Test
    public void testProcessResponse_StatusData_V2_1_ActualSerialDebug() throws Exception {
        initDeviceV2_1();

        String actualDebug = "230944,PM2.5,32.1,0.0,2450.4,102.9,17.20,18.6,29.4,0.00000,0,36.1,-6.5,13.7,16.67,27.3,2,5294.0,5322.0,0.0,0.0,200,00,0.00,0.00,0.00,0.0,983.8$";
        setupContextReceiveBuffer(context, actualDebug + "\r\n");
        when(context.getNewValue()).thenReturn("fpmtwc$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        assertEquals(32.1, ((Number) ((NumericAttribute) device.getAttrs().get("realtime_signal")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(2450.4, ((Number) ((NumericAttribute) device.getAttrs().get("power_supply")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(102.9, ((Number) ((NumericAttribute) device.getAttrs().get("ambient_pressure")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(17.20, ((Number) ((NumericAttribute) device.getAttrs().get("standard_flow")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(36.1, ((Number) ((NumericAttribute) device.getAttrs().get("detector_temp")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(-6.5, ((Number) ((NumericAttribute) device.getAttrs().get("environment_temp")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(16.67, ((Number) ((NumericAttribute) device.getAttrs().get("working_flow")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(5294.0, ((Number) ((NumericAttribute) device.getAttrs().get("blank_count_rate")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(5322.0, ((Number) ((NumericAttribute) device.getAttrs().get("measure_count_rate")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(200.0, ((Number) ((NumericAttribute) device.getAttrs().get("spot_remaining")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(983.8, ((Number) ((NumericAttribute) device.getAttrs().get("flow_total")).getState().getValue()).doubleValue(), 0.01);
    }

    @Test
    public void testProcessResponse_SettingsData_V2_1_34Params() throws Exception {
        initDeviceV2_1();

        // V2.1：34 个参数（空格分隔），无 35~58
        setupContextReceiveBuffer(context, "fpmset=-0.367 1.00000 0.108 1.00037 --- 2.000 --- 59 0.015 1.01574 --- 0.000 1.00000 "
                + "50.0 0.95299 1587 0 2 ---- 16.67 1400 --- 35 0.0 0.28092 --- --- --- --- "
                + "1.00000 0.000 SMS SMS8700Beta SMS8700BetaV1.0$\r\n");
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        NumericAttribute envPressureIntercept = (NumericAttribute) device.getAttrs().get("env_pressure_intercept");
        assertNotNull(envPressureIntercept);
        assertEquals(-0.367, ((Number) envPressureIntercept.getState().getValue()).doubleValue(), 0.001);
        TextAttribute deviceModelAttr = (TextAttribute) device.getAttrs().get("device_model");
        assertNotNull(deviceModelAttr);
        assertEquals("SMS8700Beta", deviceModelAttr.getValue());
        TextAttribute softwareVersionAttr = (TextAttribute) device.getAttrs().get("software_version");
        assertNotNull(softwareVersionAttr);
        assertTrue("software_version 应为设备返回的版本字符串（可能带 $ 或换行）",
                softwareVersionAttr.getValue() != null && softwareVersionAttr.getValue().startsWith("SMS8700BetaV1.0"));
        TextAttribute zeroPointAttr = (TextAttribute) device.getAttrs().get("zero_point");
        assertNotNull(zeroPointAttr);
        assertNull("V2.1 34 参数不包含 zero_point，应保持 null", zeroPointAttr.getValue());
    }

    /**
     * 使用实际 V2.1 串口调试数据验证仪器设置解析（实际设备返回 31 个参数，无品牌/型号/软件版本）
     */
    @Test
    public void testProcessResponse_SettingsData_V2_1_ActualSerialDebug() throws Exception {
        initDeviceV2_1();

        String actualDebug = "fpmset=1.316566 1 0.175784 1.001812 False 1 0 59 0.03753443 1.006584 0 3 1 50 0.93748 1722 0 2 0 0 1400 00:00 35 0 0.283295 0 0 0 0 1 0$";
        setupContextReceiveBuffer(context, actualDebug + "\r\n");
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        assertEquals(1.316566, ((Number) ((NumericAttribute) device.getAttrs().get("env_pressure_intercept")).getState().getValue()).doubleValue(), 0.000001);
        assertEquals(1.0, ((Number) ((NumericAttribute) device.getAttrs().get("env_pressure_slope")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(59.0, ((Number) ((NumericAttribute) device.getAttrs().get("sampling_time")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(0.03753443, ((Number) ((NumericAttribute) device.getAttrs().get("flow_intercept")).getState().getValue()).doubleValue(), 0.00000001);
        assertEquals(50.0, ((Number) ((NumericAttribute) device.getAttrs().get("humidity_setpoint")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(1722.0, ((Number) ((NumericAttribute) device.getAttrs().get("standard_film_mass")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(2.0, ((Number) ((NumericAttribute) device.getAttrs().get("counting_time")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(1400.0, ((Number) ((NumericAttribute) device.getAttrs().get("spot_quantity")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(35.0, ((Number) ((NumericAttribute) device.getAttrs().get("temp_setpoint")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(1.0, ((Number) ((NumericAttribute) device.getAttrs().get("sample_gas_temp_slope")).getState().getValue()).doubleValue(), 0.01);
        assertEquals(0.0, ((Number) ((NumericAttribute) device.getAttrs().get("sample_gas_temp_intercept")).getState().getValue()).doubleValue(), 0.01);
        assertNull("31 参数无品牌/型号/版本，应保持 null", ((TextAttribute) device.getAttrs().get("device_model")).getValue());
    }

    @Test
    public void testProcessResponse_StatusData_V2_1_RejectsTooShort() throws Exception {
        initDeviceV2_1();

        // 少于 28 段应被拒绝，不抛异常但也不更新属性
        setupContextReceiveBuffer(context, "[220554,PM10,117.3,---,2432.3,101.9,15.55,---,---,---,---,35.3,17.2,17.7,16.71,30.1,2,9187.0,9045.0$\r\n");
        when(context.getNewValue()).thenReturn("fpmtwc$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);
        assertFalse(result);
    }

    @Test
    public void testProcessResponse_SettingsData_V2_1_RejectsTooShort() throws Exception {
        initDeviceV2_1();

        // 设置响应 29 段（版本失配设备生产实况）< V2.1 最低 31 段：拒绝信号 = 命令事务失败
        StringBuilder shortSettings = new StringBuilder("fpmset=");
        for (int i = 1; i <= 29; i++) {
            shortSettings.append(i).append(i < 29 ? " " : "");
        }
        shortSettings.append("$\r\n");
        setupContextReceiveBuffer(context, shortSettings.toString());
        when(context.getNewValue()).thenReturn("fpmset$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);
        assertFalse("too-short 设置响应须判事务失败", result);
    }

    @Test
    public void testProcessResponse_HandlesAlarmData_NoAlarms() throws Exception {
        initDevice();

        // 构造无报警响应数据（9 个报警值 + 验证码）
        setupContextReceiveBuffer(context, "PMERROR:0,0,0,0,0,0,0,0,0,BE01$\r\n");
        when(context.getNewValue()).thenReturn("fpmerr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        BinaryAttribute generalAlarm = (BinaryAttribute) device.getAttrs().get("general_alarm");
        TextAttribute alarmInfo = (TextAttribute) device.getAttrs().get("alarm_info");

        Boolean generalAlarmValue = (Boolean) generalAlarm.getState().getValue();
        assertFalse("General alarm should be false", generalAlarmValue != null ? generalAlarmValue : false);
        assertNull("Alarm info should be null", alarmInfo.getValue());
    }

    @Test
    public void testProcessResponse_HandlesAlarmData_WithAlarms() throws Exception {
        initDevice();

        // 协议顺序为警9→警1：索引0=流量低(警9)，索引1=流量高(警8)
        setupContextReceiveBuffer(context, "PMERROR:1,1,0,0,0,0,0,0,0,BE01$\r\n");
        when(context.getNewValue()).thenReturn("fpmerr$".getBytes());

        Boolean result = (Boolean) invokePrivateMethod(device, "processResponse", context);

        assertTrue(result);
        BinaryAttribute generalAlarm = (BinaryAttribute) device.getAttrs().get("general_alarm");
        TextAttribute alarmInfo = (TextAttribute) device.getAttrs().get("alarm_info");

        Boolean generalAlarmValue = (Boolean) generalAlarm.getState().getValue();
        assertTrue("General alarm should be true", generalAlarmValue != null ? generalAlarmValue : false);
        assertEquals("Alarm info should contain both alarms", "流量低报警; 流量高报警", alarmInfo.getValue());
    }

    @Test
    public void testParseAlarmResponse_NoAlarms() throws Exception {
        initDevice();

        String alarmResponse = "PMERROR:0,0,0,0,0,0,0,0,0$";
        invokePrivateMethod(device, "parseAlarmResponse", alarmResponse);

        BinaryAttribute generalAlarm = (BinaryAttribute) device.getAttrs().get("general_alarm");
        TextAttribute alarmInfo = (TextAttribute) device.getAttrs().get("alarm_info");
        assertFalse((Boolean) generalAlarm.getState().getValue());
        assertNull(alarmInfo.getValue());
    }

    @Test
    public void testParseAlarmResponse_WithAlarms() throws Exception {
        initDevice();

        // 流量低报警=警9，位于响应第1位/索引0
        String alarmResponse = "PMERROR:1,0,0,0,0,0,0,0,0$";
        invokePrivateMethod(device, "parseAlarmResponse", alarmResponse);

        BinaryAttribute generalAlarm = (BinaryAttribute) device.getAttrs().get("general_alarm");
        TextAttribute alarmInfo = (TextAttribute) device.getAttrs().get("alarm_info");
        assertTrue((Boolean) generalAlarm.getState().getValue());
        assertEquals("流量低报警", alarmInfo.getValue());
    }

    // ========== 采集间隔（poll_interval_sec）测试 ==========

    /** 构造带串口通讯段的 SMS8700Beta 设备并执行 load(null)（静态 serialIntegration 已在 setUp 注入）。 */
    private SMS8700BetaDevice newLoadedDevice(Object pollIntervalSec) {
        Map<String, Object> data = new HashMap<>();
        data.put("class", "air.monitor.pm");
        data.put("model", SMS8700BetaDevice.MODEL);
        Map<String, Object> comm = new HashMap<>();
        comm.put("serial_port", "COM9");
        comm.put("baudrate", "9600");
        comm.put("data_bits", "8");
        comm.put("stop_bits", "1");
        comm.put("parity", "N");
        comm.put("timeout", 2000);
        data.put("comm_settings", comm);
        if (pollIntervalSec != null) {
            data.put("poll_interval_sec", pollIntervalSec);
        }
        ConfigEntry entry = new ConfigEntry.Builder()
                .entryId("test-entry-sms8700beta-poll")
                .coordinate("com.ecat:integration-saimosen")
                .uniqueId("SMS8700BetaPollDevice")
                .data(data)
                .build();
        SMS8700BetaDevice d = new SMS8700BetaDevice(entry);
        d.load(null);
        return d;
    }

    @Test
    public void testLoad_PollInterval_Sms8700BetaUsesBaseDefaultFiveSeconds() {
        assertEquals("缺省 poll_interval_sec 按 base 缺省档 5s",
                5000L, newLoadedDevice(null).pollIntervalMs);
        assertEquals("非法 poll_interval_sec 回退 base 缺省档 5s",
                5000L, newLoadedDevice("abc").pollIntervalMs);
        assertEquals("合法自定义 20 秒须生效",
                20000L, newLoadedDevice(20).pollIntervalMs);
        assertEquals("小数 2.5 秒须换算为 2500ms",
                2500L, newLoadedDevice("2.5").pollIntervalMs);
    }

    // ========== 自动质控测试（下发 fpmaut$ + 轮询 fpmdate$ / fpmget$） ==========

    @Test
    public void testAutoQcAttributesRegistered() throws Exception {
        device.init();

        Object cmdAttr = device.getAttrs().get("auto_qc_command");
        assertNotNull("auto_qc_command 属性应创建", cmdAttr);
        assertTrue(cmdAttr instanceof SMS8700BetaAutoQCCommandAttribute);
        assertEquals("自动质控仅保留一条下发命令（获取时间/结果改为周期轮询）",
                java.util.Collections.singletonList(SMS8700BetaAutoQCCommandAttribute.CMD_AUTO_QC_START),
                ((SMS8700BetaAutoQCCommandAttribute) cmdAttr).getCommands());

        assertTrue(device.getAttrs().get("auto_qc_time") instanceof TextAttribute);
        assertTrue(device.getAttrs().get("auto_qc_standard_mass") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("auto_qc_mass") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("auto_qc_orig_film_coefficient") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("auto_qc_film_coefficient") instanceof NumericAttribute);
        assertTrue(device.getAttrs().get("auto_qc_calibration_error") instanceof NumericAttribute);
    }

    /** 驱动命令属性内部应答解析（包可见缝）。 */
    private Boolean driveAutoQcResponse(SMS8700BetaAutoQCCommandAttribute cmdAttr, String sentCmd, String frame) throws Exception {
        ByteResponseHandlingContext<byte[]> ctx = new ByteResponseHandlingContext<>(sentCmd.getBytes());
        ctx.getReceiveBuffer().write(frame.getBytes());
        return cmdAttr.processResponse(ctx);
    }

    /** 驱动设备轮询应答解析（fpmdate$ / fpmget$ 经设备 processResponse）。 */
    private Boolean drivePolledResponse(String sentCmd, String frame) throws Exception {
        ByteResponseHandlingContext<byte[]> ctx = new ByteResponseHandlingContext<>(sentCmd.getBytes());
        ctx.getReceiveBuffer().write(frame.getBytes());
        return (Boolean) invokePrivateMethod(device, "processResponse", ctx);
    }

    @Test
    public void testAutoQcStartSuccessReportsSuccessWithoutTime() throws Exception {
        initDevice();
        SMS8700BetaAutoQCCommandAttribute cmdAttr =
                (SMS8700BetaAutoQCCommandAttribute) device.getAttrs().get("auto_qc_command");

        assertTrue(driveAutoQcResponse(cmdAttr, SMS8700BetaAutoQCCommandAttribute.CMD_AUTO_QC_START,
                "fpmautok,1A2B$\r\n"));

        TextAttribute timeAttr = (TextAttribute) device.getAttrs().get("auto_qc_time");
        assertNull("fpmautok 应答不携带仪器时间，时间由 fpmdate$ 轮询更新", timeAttr.getValue());
    }

    @Test
    public void testAutoQcStartErrorReportsFailure() throws Exception {
        initDevice();
        SMS8700BetaAutoQCCommandAttribute cmdAttr =
                (SMS8700BetaAutoQCCommandAttribute) device.getAttrs().get("auto_qc_command");

        assertFalse("fpmauterror 表示当前状态不允许自动质控，命令应报失败",
                driveAutoQcResponse(cmdAttr, SMS8700BetaAutoQCCommandAttribute.CMD_AUTO_QC_START,
                        "fpmauterror,1A2B$\r\n"));
    }

    @Test
    public void testInstrumentTimePollUpdatesFormattedTime() throws Exception {
        initDevice();

        assertTrue(drivePolledResponse("fpmdate$", "fpmdate:20261215105312,1A2B$\r\n"));

        TextAttribute timeAttr = (TextAttribute) device.getAttrs().get("auto_qc_time");
        assertEquals("仪器时间展示格式须为 yyyy-MM-dd HH:mm:ss",
                "2026-12-15 10:53:12", timeAttr.getValue());
    }

    @Test
    public void testInstrumentTimePollMalformedRejected() throws Exception {
        initDevice();

        assertFalse("非 fpmdate 应答不得当作仪器时间",
                drivePolledResponse("fpmdate$", "GARBAGE$\r\n"));
        assertFalse("时间字段非 14 位数字须拒绝",
                drivePolledResponse("fpmdate$", "fpmdate:20261215,1A2B$\r\n"));

        TextAttribute timeAttr = (TextAttribute) device.getAttrs().get("auto_qc_time");
        assertNull("非法应答不得写入仪器时间", timeAttr.getValue());
    }

    @Test
    public void testAutoQcResultPollS2UpdatesMassCoefficientsAndError() throws Exception {
        initDevice();

        assertTrue(drivePolledResponse("fpmget$", "fpmup,2,10.0,123.4,0.9876,0.9875,1.23,1A2B$\r\n"));

        NumericAttribute standardMassAttr = (NumericAttribute) device.getAttrs().get("auto_qc_standard_mass");
        NumericAttribute massAttr = (NumericAttribute) device.getAttrs().get("auto_qc_mass");
        NumericAttribute origCoefficientAttr =
                (NumericAttribute) device.getAttrs().get("auto_qc_orig_film_coefficient");
        NumericAttribute newCoefficientAttr = (NumericAttribute) device.getAttrs().get("auto_qc_film_coefficient");
        NumericAttribute errorAttr = (NumericAttribute) device.getAttrs().get("auto_qc_calibration_error");
        assertEquals(10.0, ((Number) standardMassAttr.getState().getValue()).doubleValue(), 0.000001);
        assertEquals(123.4, ((Number) massAttr.getState().getValue()).doubleValue(), 0.000001);
        assertEquals(0.9876, ((Number) origCoefficientAttr.getState().getValue()).doubleValue(), 0.000001);
        assertEquals(0.9875, ((Number) newCoefficientAttr.getState().getValue()).doubleValue(), 0.000001);
        assertEquals(1.23, ((Number) errorAttr.getState().getValue()).doubleValue(), 0.000001);
    }

    @Test
    public void testAutoQcResultPollS0S1KeepLastValue() throws Exception {
        initDevice();

        assertTrue("S=0 未下发质控指令属合法状态，不判失败",
                drivePolledResponse("fpmget$", "fpmup,0,----,----,----,----,----,1A2B$\r\n"));
        assertTrue("S=1 质控中属合法状态，不判失败",
                drivePolledResponse("fpmget$", "fpmup,1,----,----,----,----,----,1A2B$\r\n"));

        NumericAttribute massAttr = (NumericAttribute) device.getAttrs().get("auto_qc_mass");
        assertNull("无结果状态不得写入结果属性", massAttr.getState());

        // 先发布一次 S=2 有效结果，再回到 S=1：上次结果须保留
        assertTrue(drivePolledResponse("fpmget$", "fpmup,2,10.0,12.3,0.5000,0.6000,0.10,1A2B$\r\n"));
        assertTrue(drivePolledResponse("fpmget$", "fpmup,1,----,----,----,----,----,1A2B$\r\n"));
        assertEquals("无结果状态须保留上次质控结果",
                12.3, ((Number) massAttr.getState().getValue()).doubleValue(), 0.000001);
    }

    @Test
    public void testAutoQcResultPollMalformedRejected() throws Exception {
        initDevice();

        assertFalse("质控状态非数字须拒绝",
                drivePolledResponse("fpmget$", "fpmup,abc,0.1,0.2,0.3,1A2B$\r\n"));
        assertFalse("未知质控状态须拒绝",
                drivePolledResponse("fpmget$", "fpmup,9,0.1,0.2,0.3,1A2B$\r\n"));
        assertFalse("S=2 但数值字段不足须拒绝",
                drivePolledResponse("fpmget$", "fpmup,2,123.4,0.9876,1A2B$\r\n"));
        assertFalse("旧格式（无MASS标准值，4 数值字段）须拒绝",
                drivePolledResponse("fpmget$", "fpmup,2,123.4,0.9876,0.9875,1.23,1A2B$\r\n"));
        assertFalse("S=2 数值非法须拒绝",
                drivePolledResponse("fpmget$", "fpmup,2,----,----,----,----,----,1A2B$\r\n"));
        assertFalse("非 fpmup 应答须拒绝",
                drivePolledResponse("fpmget$", "GARBAGE$\r\n"));
    }

    @Test
    public void testAutoQcCommandRejectsUnregisteredCommand() throws Exception {
        initDevice();
        SMS8700BetaAutoQCCommandAttribute cmdAttr =
                (SMS8700BetaAutoQCCommandAttribute) device.getAttrs().get("auto_qc_command");

        assertFalse("未注册命令不得下发",
                cmdAttr.sendCommand("unknown_cmd").get(1, TimeUnit.SECONDS));
        assertFalse("获取结果命令已移除，不得再下发",
                cmdAttr.sendCommand("auto_qc_result").get(1, TimeUnit.SECONDS));
        verify(mockSerialSource, never()).asyncSendData(any(byte[].class));
    }

    // ========== I18n 测试 ==========

    @Test
    public void testSms8700BetaDeviceI18nDisplayNames() throws Exception {
        // 禁用i18n目录资源，确保只使用strings.json
        ResourceLoader.setLoadI18nResources(false);

        try {
            device.init();

            // 核心参数
            TestTools.assertAttributeDisplayName(device, "pm", "PM浓度");
            TestTools.assertAttributeDisplayName(device, "pm_standard", "标况浓度");
            TestTools.assertAttributeDisplayName(device, "pm_actual", "实际浓度");

            // 状态参数
            TestTools.assertAttributeDisplayName(device, "realtime_signal", "实时信号");
            TestTools.assertAttributeDisplayName(device, "power_supply", "电源组件");
            TestTools.assertAttributeDisplayName(device, "ambient_pressure", "环境大气压");
            TestTools.assertAttributeDisplayName(device, "standard_flow", "标况流量");
            TestTools.assertAttributeDisplayName(device, "sampling_pipe_temp", "采样管温度");
            TestTools.assertAttributeDisplayName(device, "chassis_temp", "机箱温度");
            TestTools.assertAttributeDisplayName(device, "detector_temp", "检测器温度");
            TestTools.assertAttributeDisplayName(device, "environment_temp", "环境温度");
            TestTools.assertAttributeDisplayName(device, "sample_gas_humidity", "样气湿度");
            TestTools.assertAttributeDisplayName(device, "working_flow", "工况流量");
            TestTools.assertAttributeDisplayName(device, "sample_gas_temp", "样气温度");
            TestTools.assertAttributeDisplayName(device, "working_status", "工作状态");
            TestTools.assertAttributeDisplayName(device, "manual_status", "手动状态");
            TestTools.assertAttributeDisplayName(device, "pm_status", "PM状态");
            TestTools.assertAttributeDisplayName(device, "blank_count_rate", "空白计数率");
            TestTools.assertAttributeDisplayName(device, "measure_count_rate", "测量计数率");
            TestTools.assertAttributeDisplayName(device, "spot_remaining", "斑点剩余");
            TestTools.assertAttributeDisplayName(device, "error_code", "错误代码");

            // 设置参数
            TestTools.assertAttributeDisplayName(device, "env_pressure_intercept", "环境压力截距");
            TestTools.assertAttributeDisplayName(device, "env_pressure_slope", "环境压力斜率");
            TestTools.assertAttributeDisplayName(device, "concentration_intercept", "浓度截距");
            TestTools.assertAttributeDisplayName(device, "sampling_time", "采样时间");
            TestTools.assertAttributeDisplayName(device, "flow_intercept", "流量截距");
            TestTools.assertAttributeDisplayName(device, "flow_slope", "流量斜率");
            TestTools.assertAttributeDisplayName(device, "humidity_intercept", "湿度截距");
            TestTools.assertAttributeDisplayName(device, "humidity_slope", "湿度斜率");
            TestTools.assertAttributeDisplayName(device, "humidity_setpoint", "湿度设定值");
            TestTools.assertAttributeDisplayName(device, "concentration_slope", "浓度斜率");
            TestTools.assertAttributeDisplayName(device, "standard_film_mass", "标准膜质量");
            TestTools.assertAttributeDisplayName(device, "work_mode", "工作模式");
            TestTools.assertAttributeDisplayName(device, "counting_time", "计数时间");
            TestTools.assertAttributeDisplayName(device, "flow_setting", "流量设置");
            TestTools.assertAttributeDisplayName(device, "spot_quantity", "斑点数量");
            TestTools.assertAttributeDisplayName(device, "temp_setpoint", "温度设定值");

            // 设备信息
            TestTools.assertAttributeDisplayName(device, "device_brand", "设备品牌");
            TestTools.assertAttributeDisplayName(device, "device_model", "设备型号");
            TestTools.assertAttributeDisplayName(device, "software_version", "软件版本");
            TestTools.assertAttributeDisplayName(device, "zero_point", "零点");
            TestTools.assertAttributeDisplayName(device, "sampling_spot_selection", "采样斑点选择");

            // 报警属性
            TestTools.assertAttributeDisplayName(device, "general_alarm", "通用报警");
            TestTools.assertAttributeDisplayName(device, "alarm_info", "报警信息");

            // 自动质控属性与命令选项
            TestTools.assertAttributeDisplayName(device, "auto_qc_command", "自动质控命令");
            TestTools.assertAttributeDisplayName(device, "auto_qc_time", "自动质控仪器时间");
            TestTools.assertAttributeDisplayName(device, "auto_qc_standard_mass", "自动质控MASS标准值");
            TestTools.assertAttributeDisplayName(device, "auto_qc_mass", "自动质控MASS计算值");
            TestTools.assertAttributeDisplayName(device, "auto_qc_orig_film_coefficient", "自动质控原Mass系数");
            TestTools.assertAttributeDisplayName(device, "auto_qc_film_coefficient", "自动质控新Mass系数");
            TestTools.assertAttributeDisplayName(device, "auto_qc_calibration_error", "自动质控校准误差");
            Map<String, String> autoQcCommands =
                    ((SMS8700BetaAutoQCCommandAttribute) device.getAttrs().get("auto_qc_command")).getOptionDict();
            assertEquals("自动质控命令仅保留一条（获取时间/结果改为轮询）", 1, autoQcCommands.size());
            assertEquals("下发自动质控", autoQcCommands.get(SMS8700BetaAutoQCCommandAttribute.CMD_AUTO_QC_START));
        } finally {
            // 恢复i18n功能
            ResourceLoader.setLoadI18nResources(true);
        }
    }

    @Test
    public void testSms8700BetaDeviceStatusPriority() throws Exception {
        ResourceLoader.setLoadI18nResources(false);

        try {
            device.init();
            // markReady 对齐生产时序：updatePMAttribute 会 publicAttrsState，未就绪撞发布门禁
            device.markReady();

            StringSelectAttribute manualStatus = (StringSelectAttribute) device.getAttrs().get("manual_status");
            StringSelectAttribute pmStatus = (StringSelectAttribute) device.getAttrs().get("pm_status");
            BinaryAttribute generalAlarm = (BinaryAttribute) device.getAttrs().get("general_alarm");
            AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");

            assertEquals("手动状态", manualStatus.getDisplayName());
            assertEquals("PM状态", pmStatus.getDisplayName());

            java.util.List<String> manualOptions = manualStatus.getOptions();
            java.util.List<String> pmOptions = pmStatus.getOptions();
            assertEquals(19, manualOptions.size());
            assertEquals(20, pmOptions.size());
            assertTrue("manual_status应包含Normal选项", manualOptions.contains("Normal"));

            Map<String, String> optionDict = manualStatus.getOptionDict();
            assertEquals("准确度检查", optionDict.get(AttributeStatus.ACCURACY_CHECK.getName()));
            assertEquals("零点校准", optionDict.get(AttributeStatus.ZERO_CALIBRATION.getName()));
            assertEquals("跨度校准", optionDict.get(AttributeStatus.SPAN_CALIBRATION.getName()));
            assertEquals("质量检查", optionDict.get(AttributeStatus.QUALITY_CHECK.getName()));
            assertEquals("检定零点漂移", optionDict.get(AttributeStatus.ZERO_DRIFT.getName()));
            assertEquals("检定跨度漂移", optionDict.get(AttributeStatus.SPAN_DRIFT.getName()));
            assertEquals("检定跨度重现性", optionDict.get(AttributeStatus.SPAN_REPRODUCIBILITY.getName()));
            assertEquals("检定多点跨度(线性)", optionDict.get(AttributeStatus.MULTI_POINT_SPAN.getName()));
            assertEquals("精密度检查", optionDict.get(AttributeStatus.PRECISION_CHECK.getName()));
            assertEquals("温度压力校准", optionDict.get(AttributeStatus.TEMP_PRESSURE_CALIBRATION.getName()));
            assertEquals("维修更换设备", optionDict.get(AttributeStatus.DEVICE_REPLACEMENT.getName()));

            // 场景1：手动状态设置（无报警、无前缀）
            manualStatus.updateValue(AttributeStatus.CALIBRATION.getName());
            Method updateMethod = SMS8700BetaDevice.class.getDeclaredMethod("updatePMAttribute", String.class);
            updateMethod.setAccessible(true);
            updateMethod.invoke(device, "PM=50.0,25.0ug/m3");

            assertEquals(AttributeStatus.CALIBRATION.getName(), pmStatus.getState().getValue());
            assertEquals(AttributeStatus.CALIBRATION.getName(), pmAttr.getState().getStatus().getName());

            // 场景2：手动状态优先于数据前缀状态
            manualStatus.updateValue(AttributeStatus.MAINTENANCE.getName());
            updateMethod.invoke(device, "*PM=55.0,28.0ug/m3");

            assertEquals(AttributeStatus.MAINTENANCE.getName(), pmStatus.getState().getValue());
            assertEquals(AttributeStatus.MAINTENANCE.getName(), pmAttr.getState().getStatus().getName());

            // 场景3：报警状态优先于数据前缀状态（当manual_status为NORMAL时）
            manualStatus.updateValue(AttributeStatus.NORMAL.getName());
            TestTools.setPrivateField(generalAlarm, "value", true);
            updateMethod.invoke(device, "%PM=60.0,30.0ug/m3");

            assertEquals(AttributeStatus.ALARM.getName(), pmStatus.getState().getValue());
            assertEquals(AttributeStatus.ALARM.getName(), pmAttr.getState().getStatus().getName());

            // 场景4：自动触发的状态（quality_check和waiting）
            TestTools.setPrivateField(generalAlarm, "value", false);
            updateMethod.invoke(device, "%PM=65.0,32.0ug/m3");
            assertEquals(AttributeStatus.QUALITY_CHECK.getName(), pmStatus.getState().getValue());

            updateMethod.invoke(device, "!PM=70.0,35.0ug/m3");
            assertEquals(AttributeStatus.WAITING.getName(), pmStatus.getState().getValue());

            assertFalse("manual_status不应包含waiting", manualOptions.contains(AttributeStatus.WAITING.getName()));
        } finally {
            ResourceLoader.setLoadI18nResources(true);
        }
    }

    /**
     * roundChain 段拆分行为等价锁：直调段体（每段=独立源锁事务里的段执行）。负向脚本还原
     * 版本失配设备现场形态——realData/alarm/time/result 可解析而 status/settings 判不可用：
     * 前五段各判 false 仍须吞 true 照发后续段，末段（fpmget$）经整轮聚合（roundCommandOutcome）
     * 上抛 false 驱动 SDK 断连态转移；正向重跑验证段一每轮覆写聚合字段、无跨轮残留。
     */
    @Test
    public void testRoundChainSegments_EquivalentToLegacyChain() throws Exception {
        initDevice();
        when(mockSerialSource.asyncSendData(any(byte[].class))).thenReturn(CompletableFuture.completedFuture(true));

        // Phase A（版本失配场景）：status/settings 解析拒绝，其余四段可解析
        reset(mockResponseHandlerStrategy);
        when(mockResponseHandlerStrategy.handleResponse(any())).thenAnswer(invocation -> {
            ByteResponseHandlingContext<byte[]> ctx = invocation.getArgument(0);
            String sentCmd = new String(ctx.getNewValue());
            String frame;
            switch (sentCmd) {
                case "fpmtwc$": frame = "GARBAGE$\r\n"; break;
                case "fpmset$": frame = "GARBAGE$\r\n"; break;
                case "fpmchr$": frame = "PM=---,113.7ug/m3,12C0$\r\n"; break;
                case "fpmerr$": frame = "PMERROR:0,0,0,0,0,0,0,0,0,BE01$\r\n"; break;
                case "fpmdate$": frame = "fpmdate:20261215105312,1A2B$\r\n"; break;
                default: frame = "fpmup,0,----,----,----,----,----,1A2B$\r\n"; break; // fpmget$：S=0 合法无结果
            }
            ctx.getReceiveBuffer().write(frame.getBytes());
            return CompletableFuture.completedFuture(invokePrivateMethod(device, "processResponse", ctx));
        });

        CompletableFuture<Boolean> seg1 = device.readRealData(mockSerialSource);
        CompletableFuture<Boolean> seg2 = device.readStatusData(mockSerialSource);
        CompletableFuture<Boolean> seg3 = device.readSettingsData(mockSerialSource);
        CompletableFuture<Boolean> seg4 = device.readAlarmData(mockSerialSource);
        CompletableFuture<Boolean> seg5 = device.readInstrumentTime(mockSerialSource);
        CompletableFuture<Boolean> seg6 = device.readAutoQcResult(mockSerialSource);

        assertTrue("段一解析成功上抛 true", seg1.get(5, TimeUnit.SECONDS));
        assertTrue("段二解析拒绝须吞 true，不得阻断后续段",
                seg2.get(5, TimeUnit.SECONDS));
        assertTrue("段三解析拒绝须吞 true，不得阻断段四",
                seg3.get(5, TimeUnit.SECONDS));
        assertTrue("段四（报警）解析成功须吞 true", seg4.get(5, TimeUnit.SECONDS));
        assertTrue("段五（仪器时间）解析成功须吞 true", seg5.get(5, TimeUnit.SECONDS));
        assertFalse("整轮聚合（status/settings 拒绝 && 其余可解析）须上抛 false",
                seg6.get(5, TimeUnit.SECONDS));
        verify(mockSerialSource, times(1)).asyncSendData("fpmchr$".getBytes());
        verify(mockSerialSource, times(1)).asyncSendData("fpmtwc$".getBytes());
        verify(mockSerialSource, times(1)).asyncSendData("fpmset$".getBytes());
        verify(mockSerialSource, times(1)).asyncSendData("fpmerr$".getBytes());
        verify(mockSerialSource, times(1)).asyncSendData("fpmdate$".getBytes());
        verify(mockSerialSource, times(1)).asyncSendData("fpmget$".getBytes());

        // Phase B（全部可解析重跑）：段一每轮先覆写聚合字段——上一轮 false 无跨轮残留
        reset(mockResponseHandlerStrategy);
        when(mockResponseHandlerStrategy.handleResponse(any())).thenAnswer(invocation -> {
            ByteResponseHandlingContext<byte[]> ctx = invocation.getArgument(0);
            String sentCmd = new String(ctx.getNewValue());
            String frame;
            switch (sentCmd) {
                case "fpmchr$": frame = "PM=---,113.7ug/m3,12C0$\r\n"; break;
                case "fpmtwc$": frame = "[220554,PM10,117.3,---,2432.3,101.9,15.55,---,---,---,---,35.3,17.2,17.7,16.71,30.1,2,"
                        + "9187.0,9045.0,---,---,348,00,---,---,---,---,---,983.9,40,17.9,101.8$\r\n"; break;
                case "fpmset$": frame = "fpmset=-0.367 1.00000 0.108 1.00037 --- 2.000 --- 59 0.015 1.01574 --- 0.000 1.00000 "
                        + "50.0 0.95299 1587 0 2 16.50 16.67 1400 --- 35 0.0 0.28092 --- --- --- --- "
                        + "1.00000 0.000 SMS SMS8700Beta SMS8700BetaV1.0 0.000 1 3 14 4 2 360 1 1 0 V20235 1 ug/m3 True False 5 --- --- --- --- --- --- --- ---,35C0$\r\n"; break;
                case "fpmerr$": frame = "PMERROR:0,0,0,0,0,0,0,0,0,BE01$\r\n"; break;
                case "fpmdate$": frame = "fpmdate:20261215105312,1A2B$\r\n"; break;
                default: frame = "fpmup,2,10.0,1524.6,0.3008,0.2632,0.15,1A2B$\r\n"; break;
            }
            ctx.getReceiveBuffer().write(frame.getBytes());
            return CompletableFuture.completedFuture(invokePrivateMethod(device, "processResponse", ctx));
        });
        CompletableFuture<Boolean> ok1 = device.readRealData(mockSerialSource);
        CompletableFuture<Boolean> ok2 = device.readStatusData(mockSerialSource);
        CompletableFuture<Boolean> ok3 = device.readSettingsData(mockSerialSource);
        CompletableFuture<Boolean> ok4 = device.readAlarmData(mockSerialSource);
        CompletableFuture<Boolean> ok5 = device.readInstrumentTime(mockSerialSource);
        CompletableFuture<Boolean> ok6 = device.readAutoQcResult(mockSerialSource);

        assertTrue(ok1.get(5, TimeUnit.SECONDS));
        assertTrue(ok2.get(5, TimeUnit.SECONDS));
        assertTrue(ok3.get(5, TimeUnit.SECONDS));
        assertTrue(ok4.get(5, TimeUnit.SECONDS));
        assertTrue(ok5.get(5, TimeUnit.SECONDS));
        assertTrue("六段全可解析时整轮聚合须为 true（段一覆写清除前轮 false 残留）",
                ok6.get(5, TimeUnit.SECONDS));
        AQAttribute pmAttr = (AQAttribute) device.getAttrs().get("pm");
        NumericAttribute realtimeSignal = (NumericAttribute) device.getAttrs().get("realtime_signal");
        NumericAttribute envPressureIntercept = (NumericAttribute) device.getAttrs().get("env_pressure_intercept");
        assertEquals("实时段报文须逐字段解析发布", 113.7,
                ((Number) pmAttr.getState().getValue()).doubleValue(), 0.01);
        assertEquals("状态段报文须逐字段解析发布", 117.3,
                ((Number) realtimeSignal.getState().getValue()).doubleValue(), 0.01);
        assertEquals("设置段报文须逐字段解析发布", -0.367,
                ((Number) envPressureIntercept.getState().getValue()).doubleValue(), 0.001);
        assertEquals("仪器时间段须发布格式化时间", "2026-12-15 10:53:12",
                ((TextAttribute) device.getAttrs().get("auto_qc_time")).getValue());
        assertEquals("质控结果段须发布 MASS 计算值", 1524.6,
                ((Number) ((NumericAttribute) device.getAttrs().get("auto_qc_mass")).getState().getValue()).doubleValue(), 0.001);
    }

    // ==================== 轮询观测垫片（句柄字段已删，经 round 入口探针观测） ====================

    /**
     * round 入口探针：每轮事务经 executePolling→submitTransaction 提交，探针桩=提交点计数 +
     * 对话以 LockBusySkippedException 失败完成——锁忙跳过语义：轮体不执行、零业务副作用、
     * 周期网格不变。latch 计满 n = 第 n 轮已发起。
     */
    private CountDownLatch pollingRoundProbe(int rounds) {
        CountDownLatch latch = new CountDownLatch(rounds);
        SerialSourceSubmitStub.skipWithLockBusy(mockSerialSource, latch::countDown);
        return latch;
    }
}
