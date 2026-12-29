# 赛默森设备集成模块 (SaimosenIntegration)

针对河北赛默森环保公司设备的 ECAT 集成模块，通过 Modbus RTU（部分型号为串口协议）接入环境监测站房设备，实现数据采集、状态监测与校准控制。

## 支持的设备类型与型号

| 设备类型 (class) | 型号 (model) | 实现类 | 协议 | 说明 |
|------------------|--------------|--------|------|------|
| `air.monitor.so2` | SMS8200 | SO2Device | Modbus RTU | SO₂ 自动分析仪 |
| `air.monitor.co` | SMS8500 | CODevice | Modbus RTU | CO 自动分析仪 |
| `air.monitor.no2` | SMS8300 | NO2Device | Modbus RTU | NOx 自动分析仪（NO/NO₂/NOx） |
| `air.monitor.o3` | SMS8400 | O3Device | Modbus RTU | O₃ 自动分析仪 |
| `air.monitor.qc` | SMS8910 | QCDevice | Modbus RTU | 质控仪（完整协议 V1，起始地址 0~232） |
| `air.monitor.qc` | SMS8910V2 | QCV2Device | Modbus RTU | 质控仪 V2（完整协议 0~277，含稳压电源与追加参数） |
| `air.monitor.calibrator` | SMS8600V1 | CalibratorDevice | Modbus RTU | 动态气体校准仪 V1 |
| `air.monitor.calibrator` | SMS8600V2 | SMS8600V2Device | 串口 | 动态气体校准仪 V2（非 Modbus） |
| `air.monitor.pm` | SMS8700 | SMS8700PMDevice | Modbus RTU | 多粒径颗粒物自动监测仪  |
| `air.monitor.pm` | SMS8700Beta | SMS8700BetaDevice | 串口 ASCII | 颗粒物自动监测仪（Beta 协议） |
| `air.monitor.pm.qc` | SMS8220 | ParticulateZeroChecker | Modbus RTU | 颗粒物零点检查仪 |
| `air.monitor.pm.qc` | SMS8240 | SMS8240Device | Modbus RTU | 双路颗粒物零点校验仪 |
| `air.monitor.pm.qc` | SMS8220V2 | SMS8220V2Device | Modbus RTU | 颗粒物零点流量自动质控仪（Modbus V2.0） |
| `power.supply.stabilizer` | IRP0501B | SmartPowerStabilizer | Modbus RTU | 智能电力稳压器 |
| `sample.tube` | SMS6930 | SampleTube | Modbus RTU | 采样管加热器 |

四参数分析仪（SO₂/CO/NOx/O₃）、质控仪、校准仪、采样管加热器、SMS8700Beta颗粒物监测仪 的轮询周期默认 **5 秒**（顶层键 `poll_interval_sec` 可配，范围 0.01-60 秒，支持小数）；
SMS8700 颗粒物监测仪默认 **10 秒**（出厂节律，配置 `poll_interval_sec` 缺省/非法时仍按 10 秒运行）。
SMS8220V2 颗粒物零点流量自动质控仪默认 **5 秒**（顶层键 `poll_interval_sec` 可配，范围 0.01-60 秒）。
配置表单中采集间隔字段位于**设备型号选择步**，按机型分档预填：单型号类按该机型分档（如仅 SMS8700 时预填 **10 秒**）；
`air.monitor.pm` 现含 SMS8700 / SMS8700Beta 两型号，选型前无法分档 → 预填通用默认 **5 秒**，运行时各机型 `load()` 仍按自身出厂档兜底（SMS8700 缺省/非法回退 10 秒，表单所见与运行时可解释）。

> SMS8700 同时暴露 `pm10` / `pm2.5` / `pm1` / `pm4` 等浓度属性

---

## 部署配置

以下为常规配置示例通讯参数：

### 站房设备

| 设备 ID | 名称 | class | 型号 | 串口 | 波特率 | Slave ID | 超时(ms) |
|---------|------|-------|------|------|--------|----------|----------|
| sms-qc | 质控仪 | air.monitor.qc | SMS8910 | COM2 | 9600 | **1** | 5000 |
| sms-calib | 校准仪 | air.monitor.calibrator | SMS 8600 | COM9 | **19200** | **1** | — |

| 设备 ID | 名称 | class | 型号 | 串口 | 波特率 | Slave ID | 超时(ms) |
|---------|------|-------|------|------|--------|----------|----------|
| sms-power | 稳压电源 | power.supply.stabilizer | SMS-POWER | COM7 | 9600 | 1 |
| sms-particulate-zero-checker | 颗粒物零点检查器 | air.monitor.pm.qc | XH2000E | COM3 | 19200 | 5 |
| sms-sample-tube | 采样总管 | sample.tube | SMS-D-H | COM9 | 9600 | 1 |

> 质控仪额外配置：`device_settings.sampling_tube_length: 4.5`（采样管长度，单位米）。

### 监测仪器
| 设备 ID | 名称 | class | 型号 | 串口 | 波特率 | Slave ID | 超时(ms) |
|---------|------|-------|------|------|--------|----------|----------|
| sms-so2 | SO2监测仪 | air.monitor.so2 | SMS8200 | COM3 | 9600 | **4** | — |
| sms-no2 | NO2监测仪 | air.monitor.no2 | SMS8300 | COM6 | 9600 | **2** | 2000 |
| sms-o3 | O3监测仪 | air.monitor.o3 | SMS8400 | COM4 | 9600 | **3** | — |
| sms-co | CO监测仪 | air.monitor.co | SMS8500 | COM5 | 9600 | **1** | — |
| sms-pm | 颗粒物监测仪 | air.monitor.pm | SMS8700 | COM7 | 9600 | **1** | 2000 |



### 通用串口参数

| 参数 | 值 |
|------|-----|
| 数据位 | 8 |
| 停止位 | 1 |
| 校验位 | N（无校验） |
| 功能码 | 03（读保持寄存器）、06（写单个寄存器） |

---

## 四参数分析仪公共校准协议（1000~1006）

SO₂、CO、NOx、O₃ 分析仪共用以下校准寄存器（与 `GasDeviceCommandAttribute` / 设备校准方法一致）：

| 地址(Dec) | 地址(Hex) | 参数 | 写入值 | 读/写 | 说明 |
|-----------|-----------|------|--------|-------|------|
| 1000 | 0x3E8 | 零点校准开始 | 0 | 写 | 进入零点校准 |
| 1001 | 0x3E9 | 零点校准确认 | 0 | 写 | 确认零点 |
| 1002 | 0x3EA | 零点校准取消 | 0 | 写 | 取消零点，恢复采样 |
| 1003 | 0x3EB | 跨度校准 | 400（或设定浓度） | 读/写 | 进入跨度校准并设定浓度 |
| 1004 | 0x3EC | 跨度校准确认 | 400 | 写 | 确认跨度 |
| 1005 | 0x3ED | 跨度校准取消 | 400 | 写 | 取消跨度，恢复采样 |
| 1006 | 0x3EE | 仪器校准状态 | — | 读 | 0=采样，1=零点，2=跨度 |

Float 类型参数占 **2 个连续寄存器**，编码为 **BADC 字序**（`convertLittleEndianByteSwapToFloat`）；U16 类型占 **1 个寄存器**。

---

## SO₂ 分析仪 (SMS8200 / SO2Device)

**Slave ID（示例配置）：4**　**波特率：9600**

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 单位 |
|---------|------|---------------|---------------|------|----------|------|
| measure_volt | 测量电压 | 0 | 0x0000 | Float | 2 | mV |
| sample_press | 样气压力 | 2 | 0x0002 | Float | 2 | kPa |
| chamber_temp | 反应室温度 | 4 | 0x0004 | Float | 2 | °C |
| sample_flow | 样气流量 | 6 | 0x0006 | Float | 2 | mL/min |
| pump_press | 泵压力 | 8 | 0x0008 | Float | 2 | kPa |
| sample_temp | 样气温度 | 10 | 0x000A | Float | 2 | °C |
| slope | 浓度斜率 | 14 | 0x000E | Float | 2 | — |
| intercept | 浓度截距 | 16 | 0x0010 | Float | 2 | — |
| so2 | SO₂浓度 | 30 | 0x001E | Float | 2 | ppb |
| device_address | 仪器地址 | 38 | 0x0026 | U16 | 1 | — |
| device_status | 仪器状态 | 39 | 0x0027 | U16 | 1 | — |
| sample_cal_valve_status | 采样校准阀状态 | 56 | 0x0038 | U16 | 1 | — |
| fault_code | 故障代码 | 63 | 0x003F | U16 | 1 | — |

校准寄存器见上文 [四参数分析仪公共校准协议](#四参数分析仪公共校准协议10001006)。

### 串口调试示例（Slave ID = 4）

```
# 读取 SO₂ 浓度（起始地址 30，Float 占 2 个寄存器）
发送：04 03 00 1E 00 02 A4 58

# 读取校准状态（起始地址 1006）
发送：04 03 03 EE 00 01 E4 2E

# 零点校准开始（写 1000 = 0）
发送：04 06 03 E8 00 00 09 EF
```

---

## CO 分析仪 (SMS8500 / CODevice)

**Slave ID（示例配置）：1**　**波特率：9600**

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 单位 |
|---------|------|---------------|---------------|------|----------|------|
| co | CO浓度 | 0 | 0x0000 | Float | 2 | ppm |
| measure_volt | 测量电压 | 2 | 0x0002 | Float | 2 | mV |
| ref_volt | 参比电压 | 4 | 0x0004 | Float | 2 | mV |
| slope | 浓度斜率 | 10 | 0x000A | Float | 2 | — |
| intercept | 浓度截距 | 12 | 0x000C | Float | 2 | — |
| sample_press | 样气压力 | 14 | 0x000E | Float | 2 | kPa |
| sample_flow | 样气流量 | 18 | 0x0012 | Float | 2 | mL/min |
| voltage_12v | 12V电压 | 60 | 0x003C | U16 | 1 | mV |
| sample_cal_status | 采样/校准状态 | 71 | 0x0047 | U16 | 1 | — |
| fault_code | 故障代码 | 72 | 0x0048 | U16 | 1 | — |

> CO 的 `0x3E8`（1000）同时作为**模式寄存器**（0=采样，1=零点，2=跨度），与 SO₂/NOx/O₃ 的命令触发语义不同。

### 串口调试示例（Slave ID = 1）

```
# 读取 CO 浓度（起始地址 0，Float 占 2 个寄存器）
发送：01 03 00 00 00 02 C4 0B

# 读取校准状态（起始地址 1006）
发送：01 03 03 EE 00 01 E4 7B
```

---

## NOx 分析仪 (SMS8300 / NO2Device)

**Slave ID（示例配置）：2**　**波特率：9600**

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 单位 |
|---------|------|---------------|---------------|------|----------|------|
| no | NO浓度 | 0 | 0x0000 | Float | 2 | ppb |
| no2 | NO₂浓度 | 2 | 0x0002 | Float | 2 | ppb |
| nox | NOx浓度 | 4 | 0x0004 | Float | 2 | ppb |
| no_measure_volt | NO测量电压 | 6 | 0x0006 | Float | 2 | mV |
| nox_measure_volt | NOx测量电压 | 8 | 0x0008 | Float | 2 | mV |
| sample_press | 样气压力 | 10 | 0x000A | Float | 2 | kPa |
| sample_temp | 样气温度 | 12 | 0x000C | Float | 2 | °C |
| sample_flow | 样气流量 | 14 | 0x000E | Float | 2 | mL/min |
| no_slope | NO浓度斜率 | 22 | 0x0016 | Float | 2 | — |
| no_intercept | NO浓度截距 | 24 | 0x0018 | Float | 2 | — |
| nox_slope | NOx浓度斜率 | 26 | 0x001A | Float | 2 | — |
| nox_intercept | NOx浓度截距 | 28 | 0x001C | Float | 2 | — |
| device_address | 仪器地址 | 58 | 0x003A | U16 | 1 | — |
| device_status | 仪器状态 | 59 | 0x003B | U16 | 1 | — |
| sample_cal_valve_status | 采样校准阀状态 | 76 | 0x004C | U16 | 1 | — |
| alarm_info | 报警信息 | 83 | 0x0053 | U16 | 1 | 按位 |
| fault_code | 故障代码 | 84 | 0x0054 | U16 | 1 | — |

### 串口调试示例（Slave ID = 2）

```
# 读取 NO 浓度（起始地址 0，Float 占 2 个寄存器）
发送：02 03 00 00 00 02 C4 38

# 读取校准状态（起始地址 1006，0=采样）
发送：02 03 03 EE 00 01 E4 48

# 跨度校准取消，恢复采样（写 1005 = 400）
发送：02 06 03 ED 01 90 18 74

# 停止校准 / 写状态寄存器为采样（写 1006 = 0）
发送：02 06 03 EE 00 00 E9 88
```

---

## O₃ 分析仪 (SMS8400 / O3Device)

**Slave ID（示例配置）：3**　**波特率：9600**

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 单位 |
|---------|------|---------------|---------------|------|----------|------|
| o3 | O₃浓度 | 0 | 0x0000 | Float | 2 | ppb |
| measure_volt | 测量电压 | 2 | 0x0002 | Float | 2 | mV |
| ref_volt | 参比电压 | 4 | 0x0004 | Float | 2 | mV |
| sample_press | 样气压力 | 6 | 0x0006 | Float | 2 | kPa |
| sample_temp | 样气温度 | 8 | 0x0008 | Float | 2 | °C |
| sample_flow | 样气流量 | 10 | 0x000A | Float | 2 | mL/min |
| slope | 浓度斜率 | 14 | 0x000E | Float | 2 | — |
| intercept | 浓度截距 | 16 | 0x0010 | Float | 2 | — |
| device_address | 仪器地址 | 40 | 0x0028 | U16 | 1 | — |
| device_status | 仪器状态 | 41 | 0x0029 | U16 | 1 | — |
| sample_cal_valve_status | 采样校准阀状态 | 53 | 0x0035 | U16 | 1 | — |
| fault_code | 故障代码 | 57 | 0x0039 | U16 | 1 | — |

### 串口调试示例（Slave ID = 3）

```
# 读取 O₃ 浓度（起始地址 0，Float 占 2 个寄存器）
发送：03 03 00 00 00 02 C5 E9

# 读取校准状态（起始地址 1006）
发送：03 03 03 EE 00 01 E5 99
```

---

## 质控仪 (SMS8910 / QCDevice)

**Slave ID（示例配置）：1**　**波特率：9600**

Float 参数为大端序，占 2 个连续寄存器；U16 占 1 个寄存器。参数起始地址范围 **0~232**（SMS8910V2 扩展至 **277**）。

### 参数寄存器地址（节选）

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 读写 |
|---------|------|---------------|---------------|------|----------|------|
| system_state | 仪器状态 | 0 | 0x0000 | U16 | 1 | R/W |
| bench_temp | 站房温度 | 1 | 0x0001 | Float | 2 | R |
| bench_humidity | 站房湿度 | 3 | 0x0003 | Float | 2 | R |
| sample_tube_temp | 采样管温度 | 5 | 0x0005 | Float | 2 | R |
| sample_tube_humidity | 采样管湿度 | 7 | 0x0007 | Float | 2 | R |
| sample_tube_flow | 采样管流速 | 9 | 0x0009 | Float | 2 | R |
| sample_tube_pressure | 采样管静压 | 11 | 0x000B | Float | 2 | R |
| station_ua | 站房A相电压 | 14 | 0x000E | Float | 2 | R |
| station_ub | 站房B相电压 | 16 | 0x0010 | Float | 2 | R |
| station_uc | 站房C相电压 | 18 | 0x0012 | Float | 2 | R |
| ac1_power | 空调1开机状态 | 46 | 0x002E | U16 | 1 | R/W |
| no_concentration_qc | NO浓度 | 274 | 0x0112 | Float | 2 | R |
| ac1_current | 空调1电流 | 276 | 0x0114 | U16 | 1 | R |
| ac2_current | 空调2电流 | 277 | 0x0115 | U16 | 1 | R |
| so2_film_changer_status | SO₂换膜状态 | 116 | 0x0074 | U16 | 1 | R |

> 完整参数表见 `QCDevice.initAttributeMap()`（共 200+ 项）。

### 串口调试示例（Slave ID = 1）

```
# 读取仪器状态（起始地址 0）
发送：01 03 00 00 00 01 84 0A

# 读取站房温度（起始地址 1，Float 占 2 个寄存器）
发送：01 03 00 01 00 02 95 CB

# 读取 SO₂ 换膜状态（起始地址 116）
发送：01 03 00 74 00 01 C4 10
```

---

## 动态气体校准仪 (SMS8600V1 / CalibratorDevice)

**Slave ID（示例配置）：1**　**波特率：19200**

Float 参数为大端序，占 2 个连续寄存器。

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 读写 |
|---------|------|---------------|---------------|------|----------|------|
| other_gas_concentration | NO/CO/SO₂生成浓度 | 0 | 0x0000 | Float | 2 | R/W |
| so2_std_gas_concentration | SO₂标气浓度 | 2 | 0x0002 | Float | 2 | R/W |
| no_std_gas_concentration | NO标气浓度 | 4 | 0x0004 | Float | 2 | R/W |
| co_std_gas_concentration | CO标气浓度 | 6 | 0x0006 | Float | 2 | R/W |
| o3_gas_concentration | O₃生成浓度 | 8 | 0x0008 | Float | 2 | R/W |
| calibrator_gas_select | 气体选择/启停 | 70 | 0x0046 | U16 | 1 | R/W |

气体选择值：Choose=待机，SO2/NO/CO/O3=对应气体，以及 GPT 相关模式。

### 串口调试示例（Slave ID = 1，19200 8N1）

```
# 读取 other_gas_concentration（起始地址 0，Float 占 2 个寄存器）
发送：01 03 00 00 00 02 C4 0B

# 选择 NO 气体并开始生成（写起始地址 0x46 = 1）
发送：01 06 00 46 00 01 A9 DF

# 恢复待机（写起始地址 0x46 = 0）
发送：01 06 00 46 00 00 68 1F
```

> **SMS8600V2** 使用串口协议（`SMS8600V2Device`），不走 Modbus，此处不适用。

---

## 多粒径颗粒物监测仪 (SMS8700 / SMS8700PMDevice)

**Slave ID（示例配置）：1**　**波特率：9600**　**轮询：默认 10 秒（`poll_interval_sec` 可配）**

对接仪器 **Modbus RTU 从站对外输出协议 v1.2**（仪器被动响应，ECAT 为主站）。  
一次读取保持寄存器 **0~27**（共 28 个），功能码 **0x03**（或 **0x04**，内容相同）。  
Float 为 IEEE754 **大端（Big-Endian）**，占 2 个连续寄存器；与四参数分析仪的 BADC 字序不同。

设备为只读从站，**不支持**写寄存器（0x06 / 0x10）。

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 单位 | 说明 |
|---------|------|---------------|---------------|------|----------|------|------|
| pm1 | PM1浓度 | 0 | 0x0000 | Float BE | 2 | µg/m³ | 浓度校准后 |
| pm2_5 | PM2.5浓度 | 2 | 0x0002 | Float BE | 2 | µg/m³ | 浓度校准后 |
| pm4 | PM4浓度 | 4 | 0x0004 | Float BE | 2 | µg/m³ | 浓度校准后 |
| pm10 | PM10浓度 | 6 | 0x0006 | Float BE | 2 | µg/m³ | 浓度校准后 |
| pm_tot | 总颗粒物浓度 | 8 | 0x0008 | Float BE | 2 | µg/m³ | 浓度校准后 |
| data_valid | PM数据有效 | 10 | 0x000A | U16 | 1 | — | 1=有效且未超时；0=无效 |
| seconds_since_pm | 距上次PM更新秒数 | 11 | 0x000B | U16 | 1 | s | 无效时为 0xFFFF |
| map_version | 寄存器映射版本 | 12 | 0x000C | U16 | 1 | — | 当前协议默认 3 |
| device_status_bits | 设备状态位 | 13 | 0x000D | U16 | 1 | — | 见下表 |
| sample_flow | 样气流量 | 14 | 0x000E | Float BE | 2 | L/min | 需 CTRL_VALID |
| sample_temp | 样气温度 | 16 | 0x0010 | Float BE | 2 | °C | 校准后 |
| sample_humidity | 样气湿度 | 18 | 0x0012 | Float BE | 2 | %RH | 校准后 |
| ambient_temperature | 环境温度 | 20 | 0x0014 | Float BE | 2 | °C | 校准后 |
| ambient_humidity | 环境湿度 | 22 | 0x0016 | Float BE | 2 | %RH | 校准后 |
| barometric_pressure | 大气压 | 24 | 0x0018 | Float BE | 2 | kPa | — |
| slave_addr_echo | 从站地址回读 | 26 | 0x001A | U16 | 1 | — | 配置地址回读 |
| （保留） | — | 27 | 0x001B | U16 | 1 | — | 读为 0 |

### DEVICE_STATUS 位定义（寄存器 13）

| 位 | 名称 | 说明 |
|----|------|------|
| bit0 | PM_VALID | 曾成功收到 PM 数据 |
| bit1 | CTRL_VALID | 曾成功收到控制板工况数据 |
| bit2 | PM_STALE | PM 数据超过超时阈值未更新（默认约 120 s） |
| bit3~15 | — | 保留为 0 |

**有效性处理（实现侧）：**

- `DATA_VALID=0` 或 `PM_STALE` 置位时，PM 浓度属性标为 `MALFUNCTION`，不作为有效浓度上报。
- 工况 Float 无单独 VALID 位，结合 `CTRL_VALID`（bit1）判定；控制板无效时工况属性标为 `MALFUNCTION`。

另有状态属性：`pm_manual_status`（手动状态）、`pm_status`（运行状态）、`general_alarm`（通用报警）。

### 逻辑设备映射

| 逻辑设备类型 | Mapping 类 | 绑定物理属性 |
|--------------|------------|--------------|
| LogicDevice-PM10 | `PM10DeviceMapping_SMS8700` | `pm10` → `pm_concentration`，以及流量/环境温湿度/气压/样气温湿度等 |
| LogicDevice-PM25 | `PM25DeviceMapping_SMS8700` | `pm2_5` → `pm_concentration`，工况映射同上 |

同一物理设备（`model=SMS8700`）可同时挂接 PM10 与 PM2.5 逻辑设备。

### 串口调试示例（Slave ID = 1）

```
# 一次读取全部（起始地址 0，28 个寄存器）
发送：01 03 00 00 00 1C 44 03

# 只读 PM（起始地址 0，10 个寄存器：PM1~PMtot）
发送：01 03 00 00 00 0A C5 CD

# 只读工况（起始地址 14，14 个寄存器）
发送：01 03 00 0E 00 0E A5 CD

# 功能码 0x04 读全部（数据与 0x03 相同）
发送：01 04 00 00 00 1C F1 C3
```

Float 解码：读出高字 `Rhi`、低字 `Rlo`，按字节序 `Rhi>>8, Rhi&0xFF, Rlo>>8, Rlo&0xFF` 拼为 IEEE754 大端 4 字节。

协议文档示例：PM2.5 = 5.98 µg/m³ → 字节 `40 BF 5C 29` → 寄存器 2=`0x40BF`(16575)、寄存器 3=`0x5C29`(23593)。

---

## 颗粒物监测仪 Beta 协议 (SMS8700Beta / SMS8700BetaDevice)

**串口 ASCII 协议**　**默认轮询：5 秒（`poll_interval_sec` 可配，0.01~60 秒）**

与 SMS8700 共用设备类型 `air.monitor.pm`，通过型号区分：SMS8700Beta 走串口 ASCII，SMS8700 走 Modbus RTU。
协议为被动应答，每轮按序下发六类命令，命令之间内置 **300ms** 留隙：

| 命令 | 用途 | 响应示例                                     |
|------|------|------------------------------------------|
| `fpmchr$` | 实时浓度 | `PM=---,113.7ug/m3,12C0$`                |
| `fpmtwc$` | 仪器状态（29 / 26 参数） | `220554,PM10,117.3,...,983.9,64897$`     |
| `fpmset$` | 仪器设置（58 / 34 参数） | `fpmset=-0.367 1.00000 ...,49345$`       |
| `fpmerr$` | 报警（9 类 + 验证码） | `PMERROR:0,0,0,0,0,0,0,0,0,BE01$`        |
| `fpmdate$` | 仪器时间 | `fpmdate:20261215105312,crc$`            |
| `fpmget$` | 自动质控结果（质控状态 S） | `fpmup,2,10.0,1524.6,0.3008,0.2632,0.15,crc$` |

完整响应帧以 `$\r\n` 结尾。可选顶层配置 `firmware_version`（缺省/非法按默认版本）：

- 缺省 / `V251110`：仪器状态 **29** 参数、仪器设置 **58** 参数（含 S4、平均温度、平均压力与参数 35~58）；
- `V2.1`：仪器状态 **26** 参数、仪器设置 **34** 参数（无 S4/平均温度/平均压力，无参数 35~58；兼容实际设备仅返回 31 个设置参数、无品牌/型号/版本的情形）。
- 版本配置仅决定**最少段数门槛**；扩展参数（状态 S4/平均温度/平均压力、设置参数 35~50、品牌/型号/版本）按**实际返回段数**解析，版本配置偏差不会丢弃已返回的参数（V1.2 现场帧 58 参数 + CRC 已回归覆盖）。

### 核心属性

| 属性 ID | 名称 | 来源 | 单位 |
|---------|------|------|------|
| pm | PM 浓度（AQAttribute，主测点） | 实时浓度（实际浓度） | µg/m³ |
| pm_standard | 标况浓度 | 实时浓度（第 1 字段） | µg/m³ |
| pm_actual | 实际浓度 | 实时浓度（第 2 字段） | µg/m³ |
| working_flow | 工况流量 | 仪器状态 | L/min |
| standard_flow | 标况流量 | 仪器状态 | L/min |
| environment_temp | 环境温度 | 仪器状态 | °C |
| sample_gas_humidity | 样气湿度 | 仪器状态 | %RH |
| ambient_pressure | 环境大气压 | 仪器状态 | kPa |
| concentration_slope / concentration_intercept | 浓度斜率 / 截距 | 仪器设置 | — |
| sampling_pipe_temp / chassis_temp / sample_gas_temp | 采样管 / 机箱 / 样气温度 | 仪器状态 | °C |
| auto_qc_time | 自动质控仪器时间（展示 `yyyy-MM-dd HH:mm:ss`） | `fpmdate` 轮询应答 | — |
| auto_qc_standard_mass | 自动质控 MASS 标准值 | `fpmget` 轮询应答（S=2） | µg |
| auto_qc_mass | 自动质控 MASS 计算值（1 位小数） | `fpmget` 轮询应答（S=2） | µg |
| auto_qc_orig_film_coefficient | 自动质控原 Mass 系数（4 位小数） | `fpmget` 轮询应答（S=2） | — |
| auto_qc_film_coefficient | 自动质控新 Mass 系数（4 位小数） | `fpmget` 轮询应答（S=2） | — |
| auto_qc_calibration_error | 自动质控校准误差（2 位小数） | `fpmget` 轮询应答（S=2） | — |

另有 `pm_status`（运行状态，只读）、`manual_status`（手动打标）、`general_alarm` / `alarm_info`（报警）、
`auto_qc_command`（自动质控命令）等状态属性，
以及实时信号、电源组件、计数器、斑点剩余、流量和、设备品牌/型号/软件版本等完整状态与设置参数（详见 `SMS8700BetaDevice.createAttributes()`）。

### 报警类型（9 类，响应顺序为警9→警1）

| 索引 | 报警 | 索引 | 报警 |
|------|------|------|------|
| 0 | 流量低报警 | 5 | 走纸报警 |
| 1 | 流量高报警 | 6 | 平台光耦失效报警 |
| 2 | 计数高报警 | 7 | 平台电机故障报警 |
| 3 | 计数低报警 | 8 | 流量校准错误报警 |
| 4 | 走纸超时报警 | — | — |

### 逻辑设备映射

| 逻辑设备类型 | Mapping 类 | 绑定物理属性 |
|--------------|------------|--------------|
| LogicDevice-PM10 | `PM10DeviceMapping_SMS8700Beta` | `pm` → `pm_concentration`；`working_flow` → `current_flow`；`environment_temp` / `sample_gas_humidity` / `ambient_pressure` → 环境温湿压；`concentration_slope` / `concentration_intercept` → 斜率/截距；`sampling_pipe_temp` / `chassis_temp` / `sample_gas_temp` → 扩展温度属性 |
| LogicDevice-PM25 | `PM25DeviceMapping_SMS8700Beta` | `pm` → `pm_concentration`，工况与环境温湿压同上；斜率/截距/命令下发不支持（`UnsupportedLogicAttribute`） |

同一物理设备（`model=SMS8700Beta`）可同时挂接 PM10 与 PM2.5 逻辑设备。

### 串口调试示例（9600 8N1）

```
# 读实时浓度（发送命令后等待以 $\r\n 结尾的完整响应）
发送：fpmchr$
收← PM=---,113.7ug/m3,12C0$

# 读仪器状态
发送：fpmtwc$
收← [220554,PM10,117.3,...,983.9$

# 读仪器设置
发送：fpmset$
收← fpmset=-0.367 1.00000 ...$

# 读报警
发送：fpmerr$
收← PMERROR:0,0,0,0,0,0,0,0,0,BE01$
```

> 手工调试时连续命令之间请留 ≥300ms 间隙（集成轮询已内置）。

### 自动质控（校准）

**下发命令**：通过物理设备的 `auto_qc_command` 命令属性下发（串口事务与周期轮询共用源锁，避免应答串帧）：

| 命令 | 下发帧 | 成功应答 | 说明 |
|------|--------|----------|------|
| `auto_qc_start`（下发自动质控） | `fpmaut$` | `fpmautok,crc$` | 失败应答 `fpmauterror,crc$`：当前状态不允许自动质控；应答不携带仪器时间 |

**周期轮询**：仪器时间与自动质控结果随轮询读取（每 5s，数采侧实时可见最近值）：

| 轮询帧 | 成功应答 | 说明 |
|--------|----------|------|
| `fpmdate$` | `fpmdate:YYYYmmddHHMMSS,crc$` | 仪器时间写入 `auto_qc_time`（展示格式 `yyyy-MM-dd HH:mm:ss`） |
| `fpmget$` | `fpmup,S,MASS标准值,MASS计算值,原Mass系数,新Mass系数,校准误差,crc$`（S=0 未下发质控 / S=1 质控中 / S=2 质控结束，计算值小数位 1、原/新系数 4、误差 2） | S=0/1 为合法无结果状态（数值位 `----`，保留上次值）；S=2 写入 `auto_qc_standard_mass` / `auto_qc_mass` / `auto_qc_orig_film_coefficient` / `auto_qc_film_coefficient` / `auto_qc_calibration_error` |

- **时间窗约束**：自动质控只能按**仪器时间**在每小时 **56~59 分**下发，其他时段设备返回 `fpmauterror`；平台时钟与仪器时钟可能存在偏差，集成只做提示日志、不阻断下发，成功与否以设备应答为准；可用轮询到的 `auto_qc_time` 核对仪器时间窗。
- **数据影响**：下位机执行自动质控期间，**下个小时的采样数据会受到影响**，请合理安排质控时间。
- 下发应答（`fpmautok` / `fpmauterror`）不携带仪器时间。

串口调试示例：

```
# 下发自动质控（仪器时间 56~59 分内）
发送：fpmaut$
收← fpmautok,1A2B$

# 轮询自动质控结果（S=0 未执行过质控 / S=1 质控进行中，均无结果）
发送：fpmget$
收← fpmup,0,----,----,----,----,----,1A2B$

# 轮询自动质控结果（S=2 质控结束，结果有效）
发送：fpmget$
收← fpmup,2,10.0,123.4,0.9876,0.9875,1.23,1A2B$

# 轮询仪器时间
发送：fpmdate$
收← fpmdate:20261215105312,1A2B$
```

---

## 颗粒物零点检查仪 (SMS8220 / ParticulateZeroChecker)

**Slave ID（示例配置）：5**　**波特率：19200**

仅命令寄存器，无周期性数据读取。

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 说明 |
|---------|------|---------------|---------------|------|
| pm10_zero_check_command | PM10零点检查-开始 | 1 | 0x0001 | 写 1 触发开始 |
| pm10_zero_check_command | PM10零点检查-停止 | 2 | 0x0002 | 写 1 触发停止 |
| pm2_5_zero_check_command | PM2.5零点检查-开始 | 3 | 0x0003 | 写 1 触发开始 |
| pm2_5_zero_check_command | PM2.5零点检查-停止 | 4 | 0x0004 | 写 1 触发停止 |

### 串口调试示例（Slave ID = 5）

```
# PM2.5 零点检查开始（写起始地址 0x03 = 1）
发送：05 06 00 03 00 01 B9 8E

# PM2.5 零点检查停止（写起始地址 0x04 = 1）
发送：05 06 00 04 00 01 08 4F
```

---

## 颗粒物零点流量自动质控仪 (SMS8220V2 / SMS8220V2Device)

**协议：** 颗粒物流量零点质控程序 Modbus RTU V2.0　**Slave ID：** 1（默认）　**波特率：** 9600-8-N-1
**默认采集周期：** 5 秒（`poll_interval_sec` 可配）

设备分两块寄存器，读取必须完整落在同一块内（跨块读取返回异常码 `0x02`）：

### 1. 控制/状态寄存器（0x0000~0x0004）

| 地址(Hex) | 属性 ID | 类型 | 读写 | 写入值 / 读回值 |
|-----------|---------|------|------|-----------------|
| 0x0002 | emergency_stop_command / emergency_brake_status | U16（状态为 StringSelect） | R/W | 写 0 = 紧急制动；读回状态 0=工作中、1=成功、2=失败 |
| 0x0003 | zero_qc_command / zero_qc_status | U16（状态为 StringSelect） | R/W | 写 0 = 零点质控开始、1 = 零点质控关闭；读回状态 0=工作中、1=成功、2=失败 |
| 0x0004 | flow_qc_command / flow_qc_status | U16（状态为 StringSelect） | R/W | 写 0 = 流量质控开始、1 = 流量质控关闭；读回状态 0=工作中、1=成功、2=失败 |

逻辑命令属性：`zero_qc_command`（start→0 / stop→1）、`flow_qc_command`（start→0 / stop→1）、`emergency_stop_command`（emergency_stop→0）。

> **读写语义：** 写入值是命令，读回值是执行状态。命令被接受后状态寄存器先置 0（工作中），PC 读取对应寄存器时 ARM 才根据球阀位置更新为 1（成功）或 2（失败）。开始成功条件：旁路阀打开、主路阀关闭；关闭成功条件：主路阀打开、旁路阀关闭。非法顺序时 ARM 只把状态写 2，不下发 MCU。球阀任一为 2（异常）时状态写 2 并写报警。

### 2. 实时数据寄存器（0x0100~0x011E，31 个）

**读取方式：** `0x03` 功能码，任意起始地址、任意长度（1~31，不跨块）。浮点为 IEEE754 单精度 ABCD（高字节在前）。

| 寄存器 | 块内偏移 | 属性 ID | 数据类型 | 说明 |
|--------|----------|---------|----------|------|
| 0x0100~0x0101 | 0~1 | runtime_seconds | U32（高字在前） | 运行时间（秒） |
| 0x0102 | 2 | relay_1 / relay_2 | U16 拆字节（StringSelect） | 高 8 位继电器 1、低 8 位继电器 2；0=断开、1=闭合（选项中文含义由 strings.json `*_options` 提供） |
| 0x0103 | 3 | relay_3 / relay_4 | U16 拆字节（StringSelect） | 高 8 位继电器 3、低 8 位继电器 4；0=断开、1=闭合 |
| 0x0104 | 4 | main_valve_state / bypass_valve_state | U16 拆字节（StringSelect） | 高 8 位主路球阀、低 8 位旁路球阀；0=关闭、1=打开、2=异常、3=动作中 |
| 0x0105~0x0106 | 5~6 | control_board_temp | Float ABCD | 控温板温度（℃） |
| 0x0107~0x0108 | 7~8 | case_temp | Float ABCD | 机箱温度（℃） |
| 0x0109~0x010A | 9~10 | ambient_temp | Float ABCD | 室外温度（℃） |
| 0x010B~0x010C | 11~12 | ambient_humidity | Float ABCD | 室外湿度（MCU 原始值，%） |
| 0x010D~0x010E | 13~14 | ambient_pressure | Float ABCD | 室外大气压（kPa，MCU hPa/10） |
| 0x010F~0x0110 | 15~16 | working_flow | Float ABCD | 工况流量（取 MCU 质量流量，L/min） |
| 0x0111~0x0112 | 17~18 | standard_flow | Float ABCD | 标况流量（按 (质量流量 - B) / K 折算，L/min） |
| 0x0113~0x0114 | 19~20 | temperature_value | Float ABCD | 温度值（℃） |
| 0x0115~0x0116 | 21~22 | absolute_pressure | Float ABCD | 绝压值（MCU 原始值，kPa） |
| 0x0117~0x0118 | 23~24 | standard_temp | Float ABCD | 标况温度值（MCU 原始值，℃） |
| 0x0119~0x011A | 25~26 | standard_pressure | Float ABCD | 标况压力值（kPa） |
| 0x011B~0x011C | 27~28 | slope | Float ABCD | 斜率 K（MCU 原始值，保留负号） |
| 0x011D~0x011E | 29~30 | intercept | Float ABCD | 截距 B（MCU 原始值，保留负号） |

### 3. 设备行为说明

- **轮询：** 周期读取控制/状态块（`0x0002~0x0004`，3 个）与实时数据块（`0x0100~0x011E`，31 个）两段独立请求；任一读取失败则全部属性置 `MALFUNCTION`、设备状态 `ALARM`，不刷新 `lastUpdated`。
- **协议校验：** 控制/状态寄存器仅接受 0/1/2，球阀状态仅接受 0/1/2/3；越界视为协议异常按通讯故障处理。
- **紧急制动：** 写 `0x0002=0` 触发，可替代开始后的关闭且不受配对顺序限制；命令属性 `emergency_stop_command` 提供 `emergency_stop`（高优先级停止指令）。
- **启动回正：** `start()` 延迟后读取实时球阀位；若不在安全位（主路开=1、旁路关=0），下发紧急制动 `0x0002=0`；可经配置 `restore_safe_on_start: false` 关闭；延迟定时器随设备移除 sweep 撤销。
- **实时数据快照：** 读取时才取快照，同一帧共用；读取实时块不会覆盖 `0x0002~0x0004` 的状态值。

### 4. 调试帧示例（Slave ID = 1）

```
# 读全部实时数据（0x0100 起 31 个寄存器）
发送：01 03 01 00 00 1F 05 FE

# 写零点质控开始（0x0003 = 0）
发送：01 06 00 03 00 00 79 CA

# 写零点质控关闭（0x0003 = 1）
发送：01 06 00 03 00 01 B8 0A

# 写流量质控开始（0x0004 = 0）
发送：01 06 00 04 00 00 C8 0B

# 写流量质控关闭（0x0004 = 1）
发送：01 06 00 04 00 01 09 CB

# 紧急制动（0x0002 = 0）
发送：01 06 00 02 00 00 28 0A

# 读零点质控状态（0x0003）
发送：01 03 00 03 00 01 74 0A
收← 01 03 02 00 00 B8 44（工作中 0）
收← 01 03 02 00 01 79 84（成功 1）
收← 01 03 02 00 02 39 85（失败 2）
```

---

## 智能电力稳压器 (IRP0501B / SmartPowerStabilizer)

**Slave ID（示例配置）：1**　**波特率：9600**

大端序，每个参数占 **1 个寄存器**，读取后按缩放系数换算（÷10 或 ÷100）。

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 缩放 |
|---------|------|---------------|---------------|------|----------|------|
| current_l1 | 第1路电流 | 0 | 0x0000 | Scaled | 1 | ÷100 |
| current_l2 | 第2路电流 | 1 | 0x0001 | Scaled | 1 | ÷100 |
| current_l3 | 第3路电流 | 2 | 0x0002 | Scaled | 1 | ÷100 |
| current_l4 | 第4路电流 | 3 | 0x0003 | Scaled | 1 | ÷100 |
| voltage_l1 | 第1路电压 | 4 | 0x0004 | Scaled | 1 | ÷10 |
| voltage_l2 | 第2路电压 | 5 | 0x0005 | Scaled | 1 | ÷10 |
| voltage_l3 | 第3路电压 | 6 | 0x0006 | Scaled | 1 | ÷10 |
| voltage_l4 | 第4路电压 | 7 | 0x0007 | Scaled | 1 | ÷10 |
| power_l1 | 第1路功率 | 8 | 0x0008 | Scaled | 1 | ÷100 |
| temperature | 温度 | 12 | 0x000C | Scaled | 1 | ÷10 |
| humidity | 湿度 | 13 | 0x000D | Scaled | 1 | ÷10 |
| relay_l1 | 第1路继电器 | 14 | 0x000E | Scaled | 1 | — |

### 串口调试示例（Slave ID = 1）

```
# 读取第1路电压（起始地址 4）
发送：01 03 00 04 00 01 C5 CB
```

---

## 采样管加热器 (SMS6930 / SampleTube)

**Slave ID（示例配置）：1**　**波特率：9600**

### 参数寄存器地址

| 属性 ID | 名称 | 起始地址(Dec) | 起始地址(Hex) | 类型 | 寄存器数 | 缩放 | 读写 |
|---------|------|---------------|---------------|------|----------|------|------|
| humidity | 样气湿度 | 0 | 0x0000 | U16 | 1 | ×10 | R |
| sample_gas_temperature | 样气温度 | 1 | 0x0001 | U16 | 1 | ×10 | R |
| calibration_status | 校准状态 | 2 | 0x0002 | U16 | 1 | — | R/W |
| device_address | 设备地址 | 4 | 0x0004 | U16 | 1 | — | R/W |
| gas_flow_rate | 样气流速 | 5 | 0x0005 | U16 | 1 | ×10 | R |
| heating_tube_actual_temp | 加热管实际温度 | 6 | 0x0006 | U16 | 1 | ×10 | R/W |
| fan_power | 风机功率 | 7 | 0x0007 | U16 | 1 | ×10 | R |
| heating_belt_power | 加热带功率 | 8 | 0x0008 | U16 | 1 | ×10 | R |
| heating_tube_target_temp | 加热管设置温度 | 10 | 0x000A | U16 | 1 | ×10 | R/W |

### 串口调试示例（Slave ID = 1）

```
# 读取样气湿度（起始地址 0）
发送：01 03 00 00 00 01 84 0A

# 设置加热管目标温度 50.0°C（写起始地址 10 = 500）
发送：01 06 00 0A 01 F4 2C 48
```

---

## 注意事项

1. 串口命名：Windows 为 `COMn`，Linux 为 `/dev/ttyUSBn` 或 `/dev/ttySn`。
2. 同一 RS485 总线上各设备 **Slave ID 不可重复**；示例配置中 CO 与质控仪、校准仪、SMS8700 示例均为 Slave ID 1，需接在不同串口上。
3. 四参数分析仪 Float 字节序为 **BADC**；质控仪/校准仪/SMS8700 为 **大端 Float**；SMS8700Beta 为 **ASCII 文本协议**，无字节序概念，调试时注意区分。
4. 校准相关操作请优先通过 `dispatch_command`（或 CO 的 `gas_device_command`）属性下发，避免直接写错寄存器。
5. SMS8700 为只读从站，勿对其写寄存器；设备侧浓度更新频率为10s一次，数采侧本集成接入多粒径颗粒物的轮询周期默认也设置为10s（顶层键 `poll_interval_sec` 可配，缺省/非法时保持 10s）。协议接入的是实时数据，请与设备首页实时更新的数据做对比，因采集轮询可能数采侧看到的数据可能较设备延后。
6. SMS8700Beta 为串口 ASCII 应答协议：四类命令之间须留 ≥300ms 间隙（集成轮询已内置，手工调试请遵守）；`firmware_version` 配错会导致状态/设置报文被判 too-short 而整轮失败，请按现场固件选择 `V251110`（缺省）或 `V2.1`。

---

## 型号接入状态
- 新增SMS8700设备实时浓度协议已接入，已真机调试（交叉线）
- 新增SMS8700Beta设备 ASCII 串口协议（实时浓度/仪器状态/仪器设置/报警四类命令 + 自动质控下发/结果读取）已接入，单元测试覆盖协议解析、自动质控应答与轮询段语义，现场联调待进行

## 协议声明

1. 核心依赖：本插件基于 **ECAT Core**（Apache License 2.0）开发，Core 项目地址：https://github.com/ecat-project/ecat-core。
2. 插件自身：本插件的源代码采用 [Apache License 2.0] 授权。
3. 合规说明：使用本插件需遵守 ECAT Core 的 Apache 2.0 协议规则，若复用 ECAT Core 代码片段，需保留原版权声明。

### 许可证获取

- ECAT Core 完整许可证：https://github.com/ecat-project/ecat-core/blob/main/LICENSE
- 本插件许可证：./LICENSE
