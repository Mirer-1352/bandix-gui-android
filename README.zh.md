# Bandix Android

[English](README.md) | 简体中文

<img src="assets/icons/bandix-128.png" width="96" height="96" alt="Bandix 图标">

[Bandix](https://github.com/timsaya/bandix) 的原生 Android 客户端。连接路由器上的 Bandix 服务后，即可在手机或平板上查看 LAN／WAN 流量并管理设备策略。

## 下载与安装

到 [GitHub Releases](https://github.com/Mirer-1352/bandix-gui-android/releases/latest) 下载 `bandix-android-*.apk`。应用支持 Android 8.0 及以上，需要能够访问正在运行的 Bandix 服务。

正式版使用独立的发布签名。如果已经安装过同包名的调试版，请先记下后端地址，再卸载调试版并安装正式版。卸载会清除本机偏好和历史缓存。

## 首次连接

1. 将手机或平板连接到可以访问路由器的网络。
2. 在路由器的 Bandix 设置中，将服务监听地址设为路由器的局域网地址。
3. 打开应用的「菜单 → 设置」，填写地址，例如 `http://192.168.1.1:8686`，点击「验证并保存」。

## 功能

- **实时监控**每秒刷新一次，最多显示过去一小时的 LAN／WAN 曲线，实际长度取决于服务端保留的采样。设备可按 IP、实时网速或用量排序，也可同时展开多台设备的上传、下载速率曲线。
- **时间线**可按起止时间、设备、小时或天、上传或下载查看用量。堆叠条按时段总量缩放，网格自动调整刻度，点按可查看精确数值。设备选择按所选区间内的总用量降序排列，支持全选。
- **设备策略**支持全局 WAN 限速、白名单、分时限速和流量配额。上传与下载分别配额需要服务端支持。

路由器上的 Bandix 负责采集流量、保存原始历史及执行策略。安卓端会在本机缓存已查询的历史区间。

## 源码与构建

Android 项目在 [`android/`](android/)，参见[构建说明](android/README.md#构建)。本项目基于 [Bandix GUI 桌面客户端](https://github.com/timsaya/bandix-gui)。
