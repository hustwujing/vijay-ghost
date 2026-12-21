# Android 私有更新

首次使用要在原密钥所在的机器上给 0.5.2（构建 15）签名，手动覆盖旧版本。保留旧应用和数据。打开手机的「设置 → 应用更新 → 选择 Mac」，选择已通过普通 SSH 验证并可浏览文件的机器。选择后立即检查一次。关闭更新会清除来源，换账号或修改主机、用户名后需重新选择。

手机回到首页 5 秒后尝试检查。成功后 6 小时内不重复自动检查，失败后至少间隔一分钟。自动检查失败时不打断操作。可以在设置中随时手动检查。下载时可选「后台下载」，回到应用后点「安装」。进程终止后重新检查并下载相同更新，可从保留的缓存继续。缓存失效时会重新下载，全部内容重新校验后才允许安装。首次安装可能需要允许本应用安装软件，最后由系统安装器确认。

## 制作与发布

每次发布都要提高 app/build.gradle 中的 versionCode，并修改 versionName。下例生成 0.5.2 的未签名 APK。后续构建替换版本号。在项目根目录运行，使用本项目的 Android SDK 和运行时资源。

```sh
TERMUX_SPLIT_APKS_FOR_RELEASE_BUILDS=1 TERMUX_APK_VERSION_TAG=0.5.2 ./gradlew :app:assembleRelease
apk=app/build/outputs/apk/release/vijay-ghost_0.5.2_arm64-v8a.apk
python3 scripts/verify-apk-runtime.py "$apk"
"$ANDROID_HOME/build-tools/36.0.0/apksigner" sign --ks "$RELEASE_KEYSTORE" --out signed.apk "$apk"
```

RELEASE_KEYSTORE 指向原正式密钥库。密码只在签名工具的交互提示中输入。APK 可在另一台机器签名，更新源 Mac 只需要拿到已签名文件。禁止将密钥放入发布目录。更新源机器装有 Android SDK Build Tools 36.0.0 时，以手机所连接的 SSH 用户运行下列命令。其他工具目录可通过 ANDROID_BUILD_TOOLS 指定。

```sh
python3 scripts/publish_update.py signed.apk --notes '新增设置中的私有更新入口'
```

发布目录为 ~/.local/share/vijay-ghost/updates/android/。发布工具检查正式证书、包名、架构、构建号和大小，先放入按摘要命名的 APK，最后替换 latest.json。发布失败保留已有清单。旧包可在确认无下载后手动清理，保留当前清单指向的文件。手机只提示更高构建号，构建 15 的手机要等到 16 或以上才会收到提示。

## 验收

保留原有机器配置，先验证旧版覆盖到 15，再以同一签名发布 16。确认检查、取消、重新下载、系统安装和原账号连接。若提示校验失败，核对正式签名和文件完整性，切勿通过卸载当前版本处理。调试包不能参与正式更新。
