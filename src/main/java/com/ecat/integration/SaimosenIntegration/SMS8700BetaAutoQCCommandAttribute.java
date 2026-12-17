package com.ecat.integration.SaimosenIntegration;

import com.ecat.core.State.AttributeClass;
import com.ecat.core.State.StringCommandAttribute;
import com.ecat.core.State.UnitInfo;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlerStrategy;
import com.ecat.integration.SerialIntegration.SendReadStrategy.ByteResponseHandlingContext;
import com.ecat.integration.SerialIntegration.SerialSource;
import com.ecat.integration.SerialIntegration.SerialTransactionStrategy;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * SMS8700Beta 颗粒物自动质控下发命令属性。
 *
 * <p>命令与协议：
 * <ul>
 *   <li>{@code auto_qc_start} → 下发 {@code fpmaut$}：成功返回 {@code fpmautok,crc$}；
 *       当前状态不允许自动质控时返回 {@code fpmauterror,crc$}。应答不携带仪器时间。</li>
 * </ul>
 *
 * <p>仪器时间（{@code fpmdate$}）与自动质控结果（{@code fpmget$}）不在此按需下发，
 * 由 {@link SMS8700BetaDevice} 周期轮询解析，保证数采侧实时可见仪器时间与最近一次质控系数。
 *
 * <p>设备约束：自动质控下发必须在颗粒物仪器时间每小时 56~59 分内，其他时段设备返回
 * {@code fpmauterror}；下位机执行自动质控期间，下个小时的采样数据会受到影响。
 * 平台时钟与仪器时钟可能存在偏差，本类只对时段做提示日志，不阻断下发（以设备应答为准）；
 * 轮询到的仪器时间（{@code auto_qc_time}）可用于核对时间窗。
 *
 * @author coffee
 */
public class SMS8700BetaAutoQCCommandAttribute extends StringCommandAttribute {

    /** 下发颗粒物自动质控指令 */
    public static final String CMD_AUTO_QC_START = "auto_qc_start";

    private static final String AUTO_QC_START_FRAME = "fpmaut$";
    private static final String START_OK_PREFIX = "fpmautok,";
    private static final String START_ERROR_PREFIX = "fpmauterror,";

    private final SerialSource serialSource;
    private final ByteResponseHandlerStrategy<byte[]> responseHandlerStrategy;
    private final Map<String, String> commandFrames = new LinkedHashMap<>();

    public SMS8700BetaAutoQCCommandAttribute(String attributeID, AttributeClass attrClass,
                                             SerialSource serialSource) {
        super(attributeID, attrClass);
        this.serialSource = serialSource;
        this.responseHandlerStrategy = new ByteResponseHandlerStrategy<>(
                serialSource,
                this::processResponse,
                this::checkByteResponse,
                this::handleException
        );
        commandFrames.put(CMD_AUTO_QC_START, AUTO_QC_START_FRAME);
        setCommands(new ArrayList<>(commandFrames.keySet()));
    }

    @Override
    protected CompletableFuture<Boolean> sendCommandImpl(String cmd) {
        String frame = commandFrames.get(cmd);
        if (frame == null) {
            log.error("SMS8700Beta 未注册的自动质控命令类型: " + cmd);
            return CompletableFuture.completedFuture(false);
        }
        warnIfOutsideAutoQcWindow();
        // 事务策略下发命令并处理响应：与周期轮询共用源锁，避免应答串帧
        return SerialTransactionStrategy.executeWithLambda(serialSource, source ->
                source.asyncSendData(frame.getBytes())
                      .thenCompose(v -> responseHandlerStrategy.handleResponse(
                              new ByteResponseHandlingContext<>(cmd.getBytes())))
        ).thenApply(result -> result != null && result);
    }

    /**
     * 下发应答解析（包可见，供同包单测直接驱动）：判定成功/失败。
     */
    Boolean processResponse(ByteResponseHandlingContext<byte[]> context) {
        String result = context.getReceiveBuffer().toString();
        if (result.endsWith("$\r\n")) {
            String payload = result.replace("\r\n", "");
            // 去掉帧尾 $，避免校验和/最后一个字段带 $ 污染解析
            if (payload.endsWith("$")) {
                payload = payload.substring(0, payload.length() - 1);
            }
            String sentCmd = new String(context.getNewValue());
            if (CMD_AUTO_QC_START.equals(sentCmd)) {
                return processStartResponse(payload);
            }
        }
        log.warn("SMS8700Beta 自动质控未识别的应答: " + result);
        return false;
    }

    private Boolean processStartResponse(String payload) {
        if (payload.startsWith(START_OK_PREFIX)) {
            log.info("SMS8700Beta 自动质控指令下发成功");
            return true;
        }
        if (payload.startsWith(START_ERROR_PREFIX)) {
            log.warn("SMS8700Beta 自动质控指令下发失败（须在仪器时间每小时 56~59 分内下发，且当前状态允许自动质控）");
            return false;
        }
        log.warn("SMS8700Beta 自动质控应答格式错误: " + payload);
        return false;
    }

    /**
     * 设备约束提示：自动质控仅允许在仪器时间每小时 56~59 分下发。平台时钟可能与仪器
     * 存在偏差，这里只提示不阻断，成功与否以设备应答 fpmautok/fpmauterror 为准。
     */
    private void warnIfOutsideAutoQcWindow() {
        int minute = LocalTime.now().getMinute();
        if (minute < 56) {
            log.warn("SMS8700Beta 自动质控命令仅允许在仪器时间每小时 56~59 分下发，当前平台时间分钟="
                    + minute + "，设备可能返回 fpmauterror");
        }
    }

    private byte[] checkByteResponse(byte[] buffer) {
        if (buffer != null && buffer.length >= 3
                && buffer[buffer.length - 3] == '$'
                && buffer[buffer.length - 2] == '\r'
                && buffer[buffer.length - 1] == '\n') {
            return buffer;
        }
        return null;
    }

    private Boolean handleException(Throwable ex) {
        log.error("SMS8700Beta 自动质控应答处理异常: " + ex.getMessage());
        return false;
    }

    @Override
    public String getDisplayValue(UnitInfo toUnit) {
        return value;
    }
}
