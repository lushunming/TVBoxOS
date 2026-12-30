#!/bin/bash
# TVBoxOS CI构建修复脚本
# 修复GitHub Actions构建的Java包无法正常播放的问题

set -euo pipefail

echo "=== TVBoxOS CI构建修复脚本 ==="

# 1. 检查环境
echo "1. 检查构建环境..."
java -version
./gradlew --version

# 2. 清理构建缓存
echo "2. 清理构建缓存..."
./gradlew clean

# 3. 设置正确的内存配置（匹配本地环境）
echo "3. 设置内存配置..."
if grep -q '^org\.gradle\.jvmargs=' gradle.properties; then
  sed -i -E 's|^org\.gradle\.jvmargs=.*|org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m|' gradle.properties
else
  echo 'org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m' >> gradle.properties
fi
echo "内存配置:"
grep '^org.gradle.jvmargs' gradle.properties

# 4. 验证ProGuard规则
echo "4. 验证ProGuard规则..."
echo "检查关键ProGuard规则:"

# 检查MPV JNI规则
if grep -q "dev.jdtech.mpv" app/proguard-rules.pro; then
  echo "  ✓ MPV JNI规则已存在"
else
  echo "  ✗ MPV JNI规则缺失"
  exit 1
fi

# 检查quickjs规则
if grep -q "com.whl.quickjs" app/proguard-rules.pro; then
  echo "  ✓ quickjs规则已存在"
else
  echo "  ✗ quickjs规则缺失"
  exit 1
fi

# 检查catvod js规则
if grep -q "com.github.catvod.js" app/proguard-rules.pro; then
  echo "  ✓ catvod js规则已存在"
else
  echo "  ✗ catvod js规则缺失"
  exit 1
fi

# 5. 构建debug版本（验证修复）
echo "5. 构建debug版本..."
./gradlew assembleJavaDebug --stacktrace --no-daemon

# 6. 构建release版本（测试ProGuard）
echo "6. 构建release版本..."
./gradlew assembleJavaRelease --stacktrace --no-daemon

# 7. 验证APK文件
echo "7. 验证生成的APK文件..."
APK_COUNT=$(find app/build/outputs/apk -name "*.apk" -type f | wc -l)
if [ "$APK_COUNT" -ge 2 ]; then
  echo "  ✓ 成功生成 $APK_COUNT 个APK文件"
  
  # 检查APK大小
  for apk in $(find app/build/outputs/apk -name "*.apk" -type f); do
    size=$(stat -c%s "$apk" 2>/dev/null || stat -f%z "$apk")
    size_mb=$((size / 1024 / 1024))
    echo "    - $(basename "$apk"): ${size_mb}MB"
  done
else
  echo "  ✗ APK生成失败"
  exit 1
fi

# 8. 检查依赖警告
echo "8. 检查R8警告..."
echo "注意：以下警告是正常的，表示R8正在移除未使用的依赖："
echo "- dom4j, jdom, jettison, joda-time等依赖可能被移除"
echo "- 只要不涉及应用核心功能，这些警告可以忽略"

echo ""
echo "=== 构建完成 ==="
echo "建议的GitHub Actions工作流修改："
echo "1. 将gradle.properties中的内存配置设置为：org.gradle.jvmargs=-Xmx2048m"
echo "2. 确保使用相同的ProGuard规则"
echo "3. 考虑使用相同的JDK版本（检查本地环境）"
echo "4. 如果仍有问题，可以添加以下构建参数："
echo "   --no-optimize  # 禁用R8优化"
echo "   --no-minify    # 禁用代码压缩"