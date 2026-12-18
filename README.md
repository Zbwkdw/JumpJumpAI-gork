# 跳一跳助手 JumpJumpAI

全自动跳一跳辅助：截屏识别棋子与平台 → 计算像素距离 → 按压屏幕 → 根据落地结果自适应学习按压系数。

> 仅供学习研究与技术演示，请遵守微信及游戏平台相关规定，勿用于违规用途。

## 功能

- **无障碍手势按压**：通过 AccessibilityService 模拟长按，控制跳跃力度
- **屏幕实时截取**：MediaProjection 捕获游戏画面
- **图像识别**：纯像素扫描定位棋子底部与下一平台中心（无需 OpenCV）
- **自适应学习**：根据跳跃后棋子位移判断「过远 / 过近 / 合适」，自动微调 `factor`
- **手动微调系数**：UI 上可 ±0.05 调整，适应不同分辨率/机型

## 核心公式

```
pressTime(ms) ≈ distance(px) × factor
```

默认 `factor = 1.35`，会持久化到本地，并在运行中学习。

## 使用步骤

1. 用 Android Studio 打开本项目，同步 Gradle，连接真机（模拟器对跳一跳支持有限）
2. 运行安装 APK
3. 打开 App → **开启无障碍服务**（系统设置里找到「跳一跳助手」并打开）
4. **申请屏幕捕获权限**
5. 打开微信 → 跳一跳 → 进入一局游戏
6. 回到本 App 点 **开始自动跳跃**，再切回游戏画面
7. 观察跳跃；若整体偏远/偏近，用 ± 按钮微调系数

## 项目结构

```
app/src/main/java/com/jumpjump/ai/
  MainActivity.kt       # 控制面板
  AutoClickService.kt   # 无障碍按压
  BotService.kt         # 前台服务：截屏循环 + 调度
  ImageDetector.kt      # 棋子 / 平台识别
  LearningEngine.kt     # 按压系数学习
  Models.kt             # 数据类
```

## 构建

- Android Studio Hedgehog+ / JDK 17
- `minSdk 26`，`targetSdk 35`
- 无需额外 NDK / OpenCV

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## 调参建议

| 现象 | 处理 |
|------|------|
| 总是跳过 | 减小系数 |
| 总是跳不到 | 增大系数 |
| 识别不到棋子 | 保证游戏全屏、亮度正常；不同皮肤可能需改 `ImageDetector` 颜色阈值 |
| 手势无效 | 确认无障碍已开启，且系统未限制该服务 |

## 已知限制

- 纯色块启发式识别，换皮肤/特殊关卡可能失败
- 透视投影下「像素距离」与真实弹道存在偏差，依赖 factor 补偿
- Android 14+ 对 MediaProjection 有额外限制，需用户每次授权
- 无法在后台对「安全」页面外自动点「再玩一局」等按钮（可自行扩展）

## 原工程问题说明

你提供的 `JumpJumpAI2-main` 无法运行的主要原因：

1. **没有自动化主循环**：只有测试按压按钮，没有截屏→识别→跳跃的调度
2. **ScreenCapture 未完成**：没有 MediaProjection + ImageReader + VirtualDisplay
3. **ImageDetector.detect() 直接返回 null**
4. **OpenCV 依赖坐标可能无效且未使用**
5. **缺少前台服务、通知渠道、必要权限**
6. **无障碍与业务逻辑未打通**

本仓库已按完整链路重写。
