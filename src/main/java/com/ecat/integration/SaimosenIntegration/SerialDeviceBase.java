package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.ConfigEntry.ConfigEntry;
import com.ecat.core.Device.DeviceBase;
import com.ecat.core.Device.DeviceStatus;
import com.ecat.core.EcatCore;
import com.ecat.core.State.*;
import com.ecat.integration.SerialIntegration.SerialCommSettings;
import com.ecat.integration.SerialIntegration.SerialInfo;
import com.ecat.integration.SerialIntegration.SerialIntegration;
import com.ecat.integration.SerialIntegration.SerialSource;

import java.util.HashMap;
import java.util.Map;

/**
 * XH device bacs class
 * @author coffee
 */
public abstract class SerialDeviceBase extends DeviceBase {

    protected static SerialIntegration serialIntegration;
    // protected SerialPort serialPort;
    protected SerialSource serialSource;
    protected SerialInfo serialInfo;

    public SerialDeviceBase(ConfigEntry entry) {
        super(entry);
    }

    protected enum AttributeType {
        NUMERIC,
        TEXT,
        SELECT
    }

    @Override
    public void load(EcatCore core) {
        super.load(core);
        if(SerialDeviceBase.serialIntegration == null) {
            SerialDeviceBase.serialIntegration = (SerialIntegration) core.getIntegrationRegistry().getIntegration("integration-serial");
        }
        if (SerialDeviceBase.serialIntegration == null) {
            throw new RuntimeException("Serial integration not found");
        }

        // comm_settings（SERIAL/TCP 两档、枚举→常量映射、flow_control、timeout、缺省同源）整体交给
        // serial 库类型化读端：TCP 档自动产出 host/port + TcpConfig（串口服务器 RTU over TCP）；
        // SERIAL 档 parity 旧值 N/E/O 在入口归一为库域 None/Even/Odd（存量 entry 零迁移）
        serialInfo = SerialCommSettings.parse(entryDataWithCanonicalCommSettings());
    }

    /**
     * 构造交给 serial 库 parse 的 entryData：SERIAL 档 parity 归一（None/Even/Odd 原样；
     * N/E/O 与大小写旧值映射为库域；域外回落 None——旧实现本就容错到无校验）；TCP 档字段原样交库。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> entryDataWithCanonicalCommSettings() {
        Map<String, Object> rawComm = (Map<String, Object>) config.get("comm_settings");
        Map<String, Object> comm = new HashMap<>();
        if (rawComm != null) {
            comm.putAll(rawComm);
        }
        if (!"tcp".equals(String.valueOf(comm.get("transport")).trim())) {
            comm.put("parity", canonicalParity(comm.get("parity")));
        }
        Map<String, Object> entryData = new HashMap<>(config);
        entryData.put("comm_settings", comm);
        return entryData;
    }

    private static String canonicalParity(Object raw) {
        String value = raw == null ? "" : raw.toString().trim();
        if ("Even".equalsIgnoreCase(value) || "E".equalsIgnoreCase(value)) {
            return "Even";
        }
        if ("Odd".equalsIgnoreCase(value) || "O".equalsIgnoreCase(value)) {
            return "Odd";
        }
        return "None";
    }

    @Override
    public void init() {
        serialSource = SerialDeviceBase.serialIntegration.register(serialInfo, this);
    }
    @Override
    public void stop() {
        // 轮询收尾不经设备 stop：SerialPolling 内部 host.onRemove 绑定，
        // 框架 cancelManagedTasks LIFO sweep 接管（18 号设计 §3.3）
    }
    @Override
    public void release() {
        // 源关闭由 register(serialInfo, this) 绑定的 RemovalHost 收割；保留 terminal
        // SerialSource view，SDK closed 后 fail-fast，release 不再手工 closePort。
    }

    protected String checkReadBuffer(String response) {
        if (response.endsWith("$")) {
            return response;
        }
        return null;
    }

    protected byte[] checkByteResponse(byte[] buffer) {
        // $ 对应的ASCII字节是 0x24，判断是否以 $ 结束
        // null/空缓冲=帧未组完，返回 null 继续等：legacy 轮询以「非 null」判定帧完整，
        // 空 byte[0] 会被当完整帧交付成空响应（2026-09-18 运行期重加全离线事故第二层根因）
        if (buffer == null || buffer.length == 0) {
            return null;
        }

        // 获取最后一个字节，判断是否是 $
        byte endChar = 0x24; // $ 符号
        if (buffer[buffer.length - 1] == endChar) {
            // 以 $ 结尾，返回完整数据
            return buffer;
        } else {
            // 不是以 $ 结尾，返回 null 表示不完整
            return null;
        }
    }

    protected Boolean handleException(Throwable ex) {
        log.error("Response handling error: " + ex.getMessage());
        return false;
    }

    // 将AttributeStatus映射到DeviceStatus的方法
    protected DeviceStatus mapToDeviceStatus(AttributeStatus attrStatus) {
        switch (attrStatus) {
            case NORMAL:
                return DeviceStatus.NORMAL;
            case CALIBRATION:
            case ZERO_CALIBRATION:
            case SPAN_CALIBRATION:
                return DeviceStatus.CALIBRATION;
            case QUALITY_CHECK:
                return DeviceStatus.DIAGNOSTIC;
            case WAITING:
                return DeviceStatus.WARM_UP;
            case MAINTENANCE:
                return DeviceStatus.RECOVERY;
            default:
                return DeviceStatus.UNKNOWN;
        }
    }

    protected AttributeStatus getDataStatus(String manualStatusAttrId){
        AttributeStatus status = AttributeStatus.NORMAL;
        // 第一步：检查 manual_status（第一优先级）
        if (manualStatusAttrId != null) {
            AttributeBase<?> manualStatusAttr = getAttrs().get(manualStatusAttrId);
            // 从不可变 state 读，getValue 已封装为 protected
            if (manualStatusAttr != null && manualStatusAttr.getState() != null && manualStatusAttr.getState().getValue() != null) {
                String manualStatusValue = (String) manualStatusAttr.getState().getValue();
                AttributeStatus manualStatus = AttributeStatus.getEnum(manualStatusValue);
                if (manualStatus != null && manualStatus != AttributeStatus.NORMAL) {
                    status = manualStatus;
                    return status;  // 手动设置的状态优先级最高，直接返回
                }
            }
        }
        return status;
    }
    /**
     * 解析数据前缀状态，结合 manual_status 确定最终状态
     * 状态优先级：手动设置状态 > 报警状态 > 数据前缀状态
     *
     * @param valueStr 原始数据字符串（可能包含前缀 * # % !）
     * @param manualStatusAttrId manual_status 属性ID（如 "so2_manual_status"）
     * @param alarmAttrId 报警属性ID（如 "GeneralAlarm"），可为 null
     * @return 最终的状态
     */
    protected AttributeStatus determineDataStatus(String valueStr, String manualStatusAttrId, String alarmAttrId) {
        AttributeStatus status = AttributeStatus.NORMAL;

        // 第一步：检查 manual_status（第一优先级）
        if (manualStatusAttrId != null) {
            AttributeBase<?> manualStatusAttr = getAttrs().get(manualStatusAttrId);
            // 从不可变 state 读，getValue 已封装为 protected
            if (manualStatusAttr != null && manualStatusAttr.getState() != null && manualStatusAttr.getState().getValue() != null) {
                String manualStatusValue = (String) manualStatusAttr.getState().getValue();
                AttributeStatus manualStatus = AttributeStatus.getEnum(manualStatusValue);
                if (manualStatus != null && manualStatus != AttributeStatus.NORMAL) {
                    status = manualStatus;
                    return status;  // 手动设置的状态优先级最高，直接返回
                }
            }
        }

        // 第二步：检查报警状态（第二优先级）
        if (alarmAttrId != null) {
            AttributeBase<?> alarmAttr = getAttrs().get(alarmAttrId);
            if (alarmAttr != null && alarmAttr instanceof BinaryAttribute) {
                BinaryAttribute binaryAlarmAttr = (BinaryAttribute) alarmAttr;
                if (binaryAlarmAttr.isOn()) {
                    status = AttributeStatus.ALARM;
                    return status;  // 报警状态优先级第二，直接返回
                }
            }
        }

        // 第三步：检查数据前缀状态（第三优先级）
        if (valueStr.startsWith("*")) {
            status = AttributeStatus.CALIBRATION;
        } else if (valueStr.startsWith("%")) {
            status = AttributeStatus.QUALITY_CHECK;
        } else if (valueStr.startsWith("!")) {
            status = AttributeStatus.WAITING;
        } else if (valueStr.startsWith("#")) {
            status = AttributeStatus.MAINTENANCE;
        }

        return status;
    }

    /**
     * 更新只读状态属性，显示最终确定的状态
     *
     * @param statusAttrId 只读状态属性ID（如 "so2_status"）
     * @param status 确定的状态
     */
    protected void updateReadonlyStatusAttribute(String statusAttrId, AttributeStatus status) {
        AttributeBase<?> statusAttr = getAttrs().get(statusAttrId);
        if (statusAttr != null && statusAttr instanceof StringSelectAttribute) {
            ((StringSelectAttribute) statusAttr).updateValue(status.getName());
        }
    }
}
