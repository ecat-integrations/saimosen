package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.EcatCore;
import com.ecat.core.Integration.IntegrationRegistry;
import com.ecat.integration.SerialIntegration.SerialIntegration;
import com.fazecast.jSerialComm.SerialPort;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 直连串口机型（SerialDeviceBase）comm_settings 加载单测：load() 已整体委托 serial 库类型化读端
 * {@code SerialCommSettings.parse}（入口先做 parity 旧值归一）。
 *
 * <p>Modbus 机型（SmsDeviceBase）不经本类——其 comm_settings 由 Modbus 仓解析，行为不变。
 */
public class CommSettingsParsingTest {

    @Mock
    private EcatCore mockEcatCore;
    @Mock
    private IntegrationRegistry mockIntegrationRegistry;
    @Mock
    private SerialIntegration mockSerialIntegration;

    private AutoCloseable mockitoCloseable;

    @Before
    public void setUp() {
        mockitoCloseable = MockitoAnnotations.openMocks(this);
        SerialDeviceBase.serialIntegration = mockSerialIntegration;
        when(mockEcatCore.getIntegrationRegistry()).thenReturn(mockIntegrationRegistry);
        when(mockIntegrationRegistry.getIntegration("integration-serial")).thenReturn(mockSerialIntegration);
    }

    @After
    public void tearDown() throws Exception {
        SerialDeviceBase.serialIntegration = null;
        mockitoCloseable.close();
    }

    /**
     * parity：canonical 原样 + 旧值 N/E/O 归一。
     */
    @Test
    public void parityCanonicalAndLegacy() {
        assertParity("None", SerialPort.NO_PARITY);
        assertParity("Even", SerialPort.EVEN_PARITY);
        assertParity("Odd", SerialPort.ODD_PARITY);
        assertParity("N", SerialPort.NO_PARITY);
        assertParity("E", SerialPort.EVEN_PARITY);
        assertParity("O", SerialPort.ODD_PARITY);
    }

    /**
     * TCP 档：host/port/transport 产出（直连串口机型同样支持串口服务器）。
     */
    @Test
    public void tcpTransport_parsesHostPortAndTransport() {
        Map<String, Object> comm = new HashMap<>();
        comm.put("transport", "tcp");
        comm.put("host", "192.168.1.50");
        comm.put("port", 4001);
        SMS8700BetaDevice device = new SMS8700BetaDevice(entry(comm));
        device.load(mockEcatCore);
        String description = device.serialInfo.toString();
        assertTrue("transport 应为 TCP，实际: " + description, description.contains("transport=TCP"));
        assertTrue("tcpHost 应取自 comm_settings.host，实际: " + description,
            description.contains("tcpHost=192.168.1.50"));
        assertTrue("tcpPort 应取自 comm_settings.port，实际: " + description,
            description.contains("tcpPort=4001"));
    }

    /**
     * TCP 档缺 host 拒绝加载。
     */
    @Test
    public void tcpTransport_missingHost_throws() {
        Map<String, Object> comm = new HashMap<>();
        comm.put("transport", "tcp");
        comm.put("port", 4001);
        SMS8700BetaDevice device = new SMS8700BetaDevice(entry(comm));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> device.load(mockEcatCore));
        assertTrue("异常消息须标明缺键 host，实际: " + ex.getMessage(),
            ex.getMessage().contains("host"));
    }

    /**
     * SERIAL 档缺 serial_port 拒绝加载。
     */
    @Test
    public void serial_missingSerialPort_throws() {
        Map<String, Object> comm = new HashMap<>();
        comm.put("baudrate", 9600);
        comm.put("data_bits", 8);
        comm.put("stop_bits", 1);
        comm.put("parity", "None");
        SMS8700BetaDevice device = new SMS8700BetaDevice(entry(comm));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> device.load(mockEcatCore));
        assertTrue("异常消息须标明缺键 serial_port，实际: " + ex.getMessage(),
            ex.getMessage().contains("serial_port"));
    }

    private void assertParity(String parity, int expected) {
        Map<String, Object> comm = new HashMap<>();
        comm.put("serial_port", "COM1");
        comm.put("baudrate", 9600);
        comm.put("data_bits", 8);
        comm.put("stop_bits", 1);
        comm.put("parity", parity);
        SMS8700BetaDevice device = new SMS8700BetaDevice(entry(comm));
        device.load(mockEcatCore);
        assertTrue("parity=" + parity + " 应映射为 " + expected + "，实际: " + device.serialInfo,
            device.serialInfo.toString().contains("parity=" + expected));
    }

    private ConfigEntry entry(Map<String, Object> comm) {
        Map<String, Object> data = new HashMap<>();
        data.put("model", SMS8700BetaDevice.MODEL);
        data.put("comm_settings", comm);
        return new ConfigEntry.Builder()
            .entryId("test-entry-comm-parsing")
            .coordinate("com.ecat:integration-saimosen")
            .uniqueId("saimosen_SNCommParsing")
            .data(data)
            .build();
    }
}
