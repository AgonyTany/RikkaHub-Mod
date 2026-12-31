# 阶段16 · 隔离的临时签名试装

这是开发分支试装准备，不是正式发布和同签名升级。保留正式签名、已有用户数据、main、updates、标签与 Release。试装证书在每次封装时随机生成，仅本次使用，不读取任何已有证书私钥或正式签名 Secret。

## 交付安全边界

仓库为公开仓库。GitHub 官方说明登录且有仓库读权限的用户可下载 Actions artifacts，不能把正式签名 APK、未加密试装 APK、签名材料或接收方私钥放在公开 artifact。试装包本身只允许上传单一 `trial.zip.age` 密文，内含试装 APK 和 `trial.json` 核验记录。无私钥、密码、明文 APK 或正式更新元数据。独立 device 门可上传仅含合成显示设置测试区域的三张 PNG 作为视觉核验证据，不含用户数据；它不是试装包的制品。

- 仅仓库所有者手动触发开发分支，固定完整 commit SHA 和基线版本，禁止 push、schedule、main、updates、tag 触发试装打包；检查实际 checkout、actor、triggering_actor，拒绝重新运行的 attempt。自动开发验证不得生成试装成品。代码及工作流需先审阅，GitHub Actions 不允许将从仅开发分支新增的 workflow_dispatch 文件视为可信的首发入口。
- GitHub 构建作业必须等待 check、device 均成功，从同一次固定候选 checkout 完成源码组装、JVM、编译及 APK 身份核验后，才允许生成并上传密文。设备门失败、取消、跳过、缺失均在封装前拒绝；封装器还要求实际工作流传入的 `RIKKA_TRIAL_DEVICE_RESULT=success`。不能先上传再补救。不得用未知手工 APK 冒称候选来源；只有受控的构建/打包工作流才能建立来源与候选的可信关联。
- 核对 `baseline.json` 的原包名、版本名、计算版本码、唯一 arm64-v8a ABI；拒绝已有 ZIP/JAR 签名或 APK signing block。执行 zipalign（16 KiB 页面兼容），使用 keytool 新建临时 PKCS12 及随机密码，apksigner 签名并完整验签；必须单一签名者、v2/v3 验证成功、证书 SHA-256 等于本次临时生成证书且不等于正式签名。原未签名 APK 不改动。
- 只有一个明确、由接收方在自己设备端生成并确认的原生 age X25519 公钥可用。无密码回退、多接收人、SSH key 抓取、私钥输入打包端。所有签名/明文暂存均在私有临时目录，完成或出错后清理；最终密文独占创建，不覆盖已有输出。
- 试装包 **不能覆盖** 已装同包名正式版本，或其他独立试装证书签名的版本。应使用确认未安装该包的独立测试机或全新模拟器；不要为试装卸载/清空现有应用数据。同一物理手机的多用户/工作资料夹不能保证不同签名彼此隔离。

GitHub Artifacts 可见性官方说明：https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts
；workflow_dispatch 默认分支文件规则：https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch
；APK签名工具：https://developer.android.com/tools/apksigner
；age 官方文档：https://github.com/FiloSottile/age

## 操作方式

依赖 Python ≥3.11、Java/keytool、Android SDK build-tools（支持 zipalign -P 16 与 apksigner）、官方 age/age-keygen，受控构建机应使用已验证的软件来源。试装触发前核对所有者、精确开发提交及版本。

接收方在自己可信设备生成独立接收密钥，不要把私钥上传聊天/仓库/CI：

```sh
age-keygen -o trial-receiver.key
age-keygen -y trial-receiver.key
```

仅将上一步的 `age1...` 公钥交给已确认的试装封装入口。发起方核对公钥和授权后，受控环境中的命令为：

```sh
python3 tools/trial_package.py seal \
  --unsigned unsigned.apk --output trial.zip.age \
  --recipient "$TRIAL_RECIPIENT" --build-tools "$BUILD_TOOLS" \
  --expected-sha "$EXPECTED_SHA" --expected-version "$EXPECTED_VERSION"
```

输出仅密文及标准输出中的 SHA-256/版本/证书身份 JSON 记录。可从公开仓下载密文，但持有对应私钥的人才可解密。age 提供加密与完整性而非发送者身份认证；**接收方必须从已确认且整轮成功的所有者手动运行记录或可信渠道独立取得密文 SHA-256、确切候选 SHA 和版本，不能相信与任意下载文件一起到达的自称校验值**。

接收方使用同一个冻结候选的工具/基线，在自己的设备进行解密和身份核验（目录 `verified-trial` 不得已存在）：

```sh
python3 tools/trial_package.py inspect \
  --sealed trial.zip.age --identity trial-receiver.key \
  --output verified-trial --build-tools "$BUILD_TOOLS" \
  --expected-sha "$EXPECTED_SHA" --expected-version "$EXPECTED_VERSION" \
  --expected-envelope-sha256 "$TRUSTED_ENVELOPE_SHA256"
```

核验通过才创建 `verified-trial/trial.apk` 和 `trial.json`，保留密文原件；密文篡改、错误接收人、错误版本/签名/摘要均拒绝。通过此核验不等于已经安装或实机测试。确认试装结果后也不能直接将本 APK 当正式发布包，正式签名和发布仍走独立已审批流程。

## 验证

常规 Python 套件自动包含无密钥前置检查、身份/签名/路径/覆盖拒绝、GitHub开发手动触发限制测试。额外实际签名与加密回归使用 SDK 生成的无业务代码合成 APK、临时 PKCS12、两把测试 age 接收密钥和全部真实命令行工具；测试目录退出即清理，不使用生产秘密。执行：

```sh
RIKKA_TRIAL_REAL_TESTS=1 \
RIKKA_TRIAL_BUILD_TOOLS="$BUILD_TOOLS" \
RIKKA_TRIAL_ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar" \
python3 -m unittest discover -s tests -p test_trial_package.py -v
```

实际集成测试证明加密、证书、元数据、安全失败分支，不证明 RikkaHub 真实试装 APK 已生成、交付或安装。真实候选试装必须另行由已授权的手动流程生成密文并交付确认接收方；实体 Android 设备验收独立记录。
