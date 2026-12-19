package com.ecat.integration.SaimosenIntegration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.ecat.core.State.AttributeClass;
import com.ecat.core.State.AttributeStatus;
import com.ecat.core.State.StringCommandAttribute;
import com.ecat.core.State.UnitInfo;
import com.ecat.integration.ModbusIntegration.ModbusSource;
import com.ecat.integration.ModbusIntegration.ModbusTransactionStrategy;

/**
 * SMS8220V2 颗粒物零点流量自动质控仪单寄存器命令属性（Modbus 功能码 06 写单寄存器）。
 *
 * <p>命令与寄存器值映射由构造方传入：
 * <ul>
 *   <li>{@code zero_qc_command}：0x0003，start=0 / stop=1</li>
 *   <li>{@code flow_qc_command}：0x0004，start=0 / stop=1</li>
 *   <li>{@code emergency_stop_command}：0x0002，emergency_stop=0</li>
 * </ul>
 *
 * <p>写回显（Modbus 06 响应）无异常即视为命令已被设备接受；执行结果需读对应状态寄存器
 * （0 工作中 / 1 成功 / 2 失败），由设备轮询属性暴露，不在命令属性内等待。
 *
 * @author cohobo
 */
public class SMS8220V2QcCommandAttribute extends StringCommandAttribute {

    private final ModbusSource modbusSource;
    private final int registerAddress;
    private final Map<String, Integer> commandValues;

    public SMS8220V2QcCommandAttribute(String attributeID, AttributeClass attrClass,
                                       ModbusSource modbusSource, int registerAddress,
                                       Map<String, Integer> commandValues) {
        super(attributeID, attrClass);
        if (modbusSource == null) {
            throw new IllegalArgumentException("modbusSource 不能为空");
        }
        if (commandValues == null || commandValues.isEmpty()) {
            throw new IllegalArgumentException("commandValues 不能为空");
        }
        this.modbusSource = modbusSource;
        this.registerAddress = registerAddress;
        this.commandValues = new LinkedHashMap<>(commandValues);
        setCommands(new ArrayList<>(this.commandValues.keySet()));
    }

    @Override
    protected CompletableFuture<Boolean> sendCommandImpl(String cmd) {
        Integer writeValue = commandValues.get(cmd);
        if (writeValue == null) {
            log.error("SMS8220V2 未注册的命令: " + cmd);
            return CompletableFuture.completedFuture(false);
        }
        return ModbusTransactionStrategy.executeWithLambda(modbusSource, source ->
                source.writeRegister(registerAddress, writeValue)
                        .thenCompose(response -> {
                            if (response == null || response.isException()) {
                                throw new RuntimeException("SMS8220V2 命令下发失败: register="
                                        + String.format("0x%04X", registerAddress) + ", value=" + writeValue
                                        + ", cmd=" + cmd + ", reason="
                                        + (response != null ? response.getExceptionMessage() : "无响应(设备离线/传输失败)"));
                            }
                            // 命令已被设备接受，命令属性视为有效（避免停留在历史异常态）
                            setStatus(AttributeStatus.NORMAL);
                            return CompletableFuture.completedFuture(Boolean.TRUE);
                        }));
    }

    /**
     * 设备轮询成功时刷新命令属性的在线状态：保持当前值，置 NORMAL 并刷新更新时间，
     * 使命令属性随设备在线状态显示为正常/在线，而不是停留在离线或运行不良。
     */
    public void refreshOnlineStatus() {
        updateValue(value, AttributeStatus.NORMAL);
    }

    @Override
    public String getDisplayValue(UnitInfo toUnit) {
        return value;
    }
}
