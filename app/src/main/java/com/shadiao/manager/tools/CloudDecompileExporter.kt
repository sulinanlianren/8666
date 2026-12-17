package com.shadiao.manager.tools

import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

/**
 * 云端极速拆包引擎：通过 GitHub Actions 云端 6G 大内存机器自动反编译 APK，
 * 自动输出「1完整全量包.zip」和「2AI专用精简包.zip」并下载回本地目录。
 */
object CloudDecompileExporter {

    private const val WORKFLOW_PATH = ".github/workflows/decompile-apk.yml"

    data class CloudConfig(
        val token: String,
        val owner: String,
        val repo: String,
        val branch: String = "main"
    )

    data class CloudExportResult(
        val primaryFile: File,
        val outputFiles: List<File>,
        val runUrl: String
    )

    private val WORKFLOW_YML = """
name: 云端自动拆解APK安装包

on:
  push:
    paths:
      - "input_apk/*.apk"
  workflow_dispatch:
    inputs:
      apk_url:
        description: "安装包下载直链（如果已经把APK放进 input_apk 文件夹，这里留空即可）"
        required: false
        default: ""
      release_asset_id:
        description: "内部临时附件ID（软件自动传入）"
        required: false
        default: ""
      apk_name:
        description: "安装包文件名"
        required: false
        default: "target.apk"

permissions:
  contents: read

jobs:
  decompile:
    runs-on: ubuntu-latest
    steps:
      - name: 拉取仓库文件
        uses: actions/checkout@v4

      - name: 准备云端拆包环境
        run: |
          sudo apt-get update -y
          sudo apt-get install -y openjdk-17-jdk wget unzip zip python3
          JADX_VER="1.5.1"
          wget -q "https://github.com/skylot/jadx/releases/download/v${'$'}{JADX_VER}/jadx-${'$'}{JADX_VER}.zip" -O jadx.zip
          mkdir -p "${'$'}HOME/jadx"
          unzip -q jadx.zip -d "${'$'}HOME/jadx"
          chmod +x "${'$'}HOME/jadx/bin/jadx"

      - name: 准备待拆解的安装包
        env:
          APK_URL: ${'$'}{{ github.event.inputs.apk_url }}
          ASSET_ID: ${'$'}{{ github.event.inputs.release_asset_id }}
          APK_NAME: ${'$'}{{ github.event.inputs.apk_name }}
          GH_TOKEN: ${'$'}{{ github.token }}
        run: |
          mkdir -p work_apk work_out work_zips
          safe_name="${'$'}{APK_NAME:-target.apk}"
          if [ -n "${'$'}ASSET_ID" ]; then
            echo "正在从云端高速通道拉取安装包 (${'$'}safe_name)..."
            curl -fSL -H "Authorization: Bearer ${'$'}GH_TOKEN" -H "Accept: application/octet-stream"               "https://api.github.com/repos/${'$'}{{ github.repository }}/releases/assets/${'$'}ASSET_ID"               -o "work_apk/${'$'}safe_name"
          elif [ -n "${'$'}APK_URL" ]; then
            echo "正在从链接下载安装包..."
            wget -L -O "work_apk/${'$'}safe_name" "${'$'}APK_URL"
          elif [ -d "input_apk" ] && ls input_apk/*.apk 1> /dev/null 2>&1; then
            cp input_apk/*.apk work_apk/
          else
            echo "❌ 没有找到安装包！请把 .apk 文件放进 input_apk 文件夹后再上传。"
            exit 1
          fi

      - name: 开始云端大内存拆解（双包输出）
        run: |
          export JAVA_OPTS="-Xmx6g"
          for apk in work_apk/*.apk; do
            base=${'$'}(basename "${'$'}apk" .apk)
            out_dir="work_out/${'$'}{base}_源码工程"
            slim_dir="work_out/${'$'}{base}_AI精简源码"
            mkdir -p "${'$'}out_dir" "${'$'}slim_dir"

            echo "正在拆解: ${'$'}apk"
            target_apk="${'$'}apk"
            "${'$'}HOME/jadx/bin/jadx" -j 4 --show-bad-code --deobf --deobf-min 2 --deobf-max 64 --deobf-use-sourcename --rename-flags valid,printable -d "${'$'}out_dir" "${'$'}target_apk" || true
            src_cnt=${'$'}(find "${'$'}out_dir/sources" -type f \( -name "*.java" -o -name "*.kt" \) 2>/dev/null | wc -l)
            if [ "${'$'}src_cnt" -eq 0 ]; then
              echo "原包未拆出源码，尝试修复 ZIP 结构后重拆..."
              fixed_apk="work_apk/${'$'}{base}_fixed.apk"
              if zip -FF "${'$'}apk" --out "${'$'}fixed_apk" -q </dev/null >/dev/null 2>&1 && [ -s "${'$'}fixed_apk" ]; then
                target_apk="${'$'}fixed_apk"
                rm -rf "${'$'}out_dir"/*
                "${'$'}HOME/jadx/bin/jadx" -j 4 --show-bad-code --deobf --deobf-min 2 --deobf-max 64 --deobf-use-sourcename --rename-flags valid,printable -d "${'$'}out_dir" "${'$'}target_apk" || true
                src_cnt=${'$'}(find "${'$'}out_dir/sources" -type f \( -name "*.java" -o -name "*.kt" \) 2>/dev/null | wc -l)
              fi
            fi
            if [ "${'$'}src_cnt" -eq 0 ]; then
              echo "❌ 未能从安装包拆出任何 Java/Kotlin 源码（可能经过加固或加密保护），已拦截空包上传"
              exit 1
            fi
            echo 'IyEvdXNyL2Jpbi9lbnYgcHl0aG9uMwppbXBvcnQgb3MKaW1wb3J0IHJlCmltcG9ydCBzeXMKaW1wb3J0IGJhc2U2NAoKZGVmIGlzX2NsZWFuX3RleHQoczogc3RyKSAtPiBib29sOgogICAgaWYgbm90IHMgb3IgbGVuKHMpIDwgMyBvciBsZW4ocykgPiAyNTY6CiAgICAgICAgcmV0dXJuIEZhbHNlCiAgICBpZiBzLnN0cmlwKCkgPT0gIiIgb3Igcy5zdHJpcCgpLmlzZGlnaXQoKToKICAgICAgICByZXR1cm4gRmFsc2UKICAgIGNqa19vcl9hc2NpaSA9IDAKICAgIGZvciBjaCBpbiBzOgogICAgICAgIG8gPSBvcmQoY2gpCiAgICAgICAgaWYgMHgyMCA8PSBvIDw9IDB4N0Ugb3IgY2ggaW4gJ1x0XHJcbic6CiAgICAgICAgICAgIGNqa19vcl9hc2NpaSArPSAxCiAgICAgICAgZWxpZiAweDRFMDAgPD0gbyA8PSAweDlGRkYgb3IgMHgzMDAwIDw9IG8gPD0gMHgzMDNGIG9yIDB4RkYwMCA8PSBvIDw9IDB4RkZFRjoKICAgICAgICAgICAgY2prX29yX2FzY2lpICs9IDEKICAgICAgICBlbHNlOgogICAgICAgICAgICByZXR1cm4gRmFsc2UKICAgIGhhc19tZWFuaW5nZnVsID0gYW55KCgnYScgPD0gYy5sb3dlcigpIDw9ICd6Jykgb3IgKCcwJyA8PSBjIDw9ICc5Jykgb3IgKDB4NEUwMCA8PSBvcmQoYykgPD0gMHg5RkZGKSBmb3IgYyBpbiBzKQogICAgcmV0dXJuIGhhc19tZWFuaW5nZnVsIGFuZCBjamtfb3JfYXNjaWkgPT0gbGVuKHMpCgpkZWYgdHJ5X2RlY29kZV9ieXRlcyhiOiBieXRlcyk6CiAgICB0cnk6CiAgICAgICAgdCA9IGIuZGVjb2RlKCd1dGYtOCcpCiAgICAgICAgaWYgaXNfY2xlYW5fdGV4dCh0KToKICAgICAgICAgICAgcmV0dXJuIHQKICAgIGV4Y2VwdCBFeGNlcHRpb246CiAgICAgICAgcGFzcwogICAgcmV0dXJuIE5vbmUKCmRlZiBkZWNvZGVfdW5pY29kZV9lc2NhcGVzKHM6IHN0cik6CiAgICBpZiAnXFx1JyBub3QgaW4gczoKICAgICAgICByZXR1cm4gTm9uZQogICAgdHJ5OgogICAgICAgIGRlYyA9IHJlLnN1YihyJ1xcdShbMC05YS1mQS1GXXs0fSknLCBsYW1iZGEgbTogY2hyKGludChtLmdyb3VwKDEpLCAxNikpLCBzKQogICAgICAgIGlmIGRlYyAhPSBzIGFuZCBpc19jbGVhbl90ZXh0KGRlYyk6CiAgICAgICAgICAgIHJldHVybiBkZWMKICAgIGV4Y2VwdCBFeGNlcHRpb246CiAgICAgICAgcGFzcwogICAgcmV0dXJuIE5vbmUKCmRlZiBkZWNvZGVfYmFzZTY0X3N0cihzOiBzdHIpOgogICAgaWYgbGVuKHMpIDwgOCBvciBsZW4ocykgJSA0ICE9IDA6CiAgICAgICAgcmV0dXJuIE5vbmUKICAgIGlmIG5vdCByZS5mdWxsbWF0Y2gocidbQS1aYS16MC05Ky9dKz17MCwyfScsIHMpOgogICAgICAgIHJldHVybiBOb25lCiAgICBpZiBzLmlzYWxwaGEoKSBhbmQgbGVuKHMpIDw9IDE2IGFuZCBub3Qgcy5lbmRzd2l0aCgnPScpOgogICAgICAgIHJldHVybiBOb25lCiAgICB0cnk6CiAgICAgICAgcmF3ID0gYmFzZTY0LmI2NGRlY29kZShzLCB2YWxpZGF0ZT1UcnVlKQogICAgICAgIHJldHVybiB0cnlfZGVjb2RlX2J5dGVzKHJhdykKICAgIGV4Y2VwdCBFeGNlcHRpb246CiAgICAgICAgcmV0dXJuIE5vbmUKCmRlZiBkZWNvZGVfaGV4X3N0cihzOiBzdHIpOgogICAgaWYgbGVuKHMpIDwgOCBvciBsZW4ocykgJSAyICE9IDA6CiAgICAgICAgcmV0dXJuIE5vbmUKICAgIGlmIG5vdCByZS5mdWxsbWF0Y2gocidbMC05YS1mQS1GXSsnLCBzKToKICAgICAgICByZXR1cm4gTm9uZQogICAgdHJ5OgogICAgICAgIHJhdyA9IGJ5dGVzLmZyb21oZXgocykKICAgICAgICByZXR1cm4gdHJ5X2RlY29kZV9ieXRlcyhyYXcpCiAgICBleGNlcHQgRXhjZXB0aW9uOgogICAgICAgIHJldHVybiBOb25lCgpkZWYgZGVjb2RlX2J5dGVfYXJyYXkobnVtc19zdHI6IHN0cik6CiAgICBwYXJ0cyA9IFtwLnN0cmlwKCkgZm9yIHAgaW4gbnVtc19zdHIuc3BsaXQoJywnKSBpZiBwLnN0cmlwKCldCiAgICBpZiBsZW4ocGFydHMpIDwgMyBvciBsZW4ocGFydHMpID4gMjU2OgogICAgICAgIHJldHVybiBOb25lCiAgICBhcnIgPSBbXQogICAgZm9yIHAgaW4gcGFydHM6CiAgICAgICAgcF9jbGVhbiA9IHJlLnN1YihyJ1woXHMqYnl0ZVxzKlwpJywgJycsIHApLnN0cmlwKCkKICAgICAgICB0cnk6CiAgICAgICAgICAgIHYgPSBpbnQocF9jbGVhbiwgMCkgJiAweEZGCiAgICAgICAgICAgIGFyci5hcHBlbmQodikKICAgICAgICBleGNlcHQgRXhjZXB0aW9uOgogICAgICAgICAgICByZXR1cm4gTm9uZQogICAgcmF3ID0gYnl0ZXMoYXJyKQogICAgZGlyZWN0ID0gdHJ5X2RlY29kZV9ieXRlcyhyYXcpCiAgICBpZiBkaXJlY3Q6CiAgICAgICAgcmV0dXJuICgiYnl0ZVtdIiwgZGlyZWN0KQogICAgZm9yIGtleSBpbiByYW5nZSgxLCAyNTYpOgogICAgICAgIHhvcmVkID0gYnl0ZXMoeCBeIGtleSBmb3IgeCBpbiBhcnIpCiAgICAgICAgdCA9IHRyeV9kZWNvZGVfYnl0ZXMoeG9yZWQpCiAgICAgICAgaWYgdDoKICAgICAgICAgICAgcmV0dXJuIChmImJ5dGVbXV4weHtrZXk6MDJYfSIsIHQpCiAgICByZXR1cm4gTm9uZQoKZGVmIHByb2Nlc3NfZmlsZShmcGF0aDogc3RyLCByZWxfcGF0aDogc3RyLCBzdW1tYXJ5OiBsaXN0KToKICAgIHRyeToKICAgICAgICB3aXRoIG9wZW4oZnBhdGgsICdyJywgZW5jb2Rpbmc9J3V0Zi04JywgZXJyb3JzPSdpZ25vcmUnKSBhcyBmOgogICAgICAgICAgICBsaW5lcyA9IGYucmVhZGxpbmVzKCkKICAgIGV4Y2VwdCBFeGNlcHRpb246CiAgICAgICAgcmV0dXJuCiAgICBjaGFuZ2VkID0gRmFsc2UKICAgIG5ld19saW5lcyA9IFtdCiAgICByZV9zdHIgPSByZS5jb21waWxlKHInIigoPzpbXiJcXF18XFwuKSopIicpCiAgICByZV9ieXRlcyA9IHJlLmNvbXBpbGUociduZXdccytieXRlXHMqXFtccypcXVxzKlx7KFtefV0rKVx9JykKICAgIHJlX3JldiA9IHJlLmNvbXBpbGUociduZXdccytTdHJpbmdCdWlsZGVyXHMqXChccyoiKCg/OlteIlxcXXxcXC4pKikiXHMqXClccypcLnJldmVyc2VccypcKFxzKlwpJykKCiAgICBmb3IgaWR4LCBsaW5lIGluIGVudW1lcmF0ZShsaW5lcywgMSk6CiAgICAgICAgbm90ZXMgPSBbXQogICAgICAgIGZvciBtIGluIHJlX3Jldi5maW5kaXRlcihsaW5lKToKICAgICAgICAgICAgcmV2ID0gbS5ncm91cCgxKVs6Oi0xXQogICAgICAgICAgICBpZiBpc19jbGVhbl90ZXh0KHJldik6CiAgICAgICAgICAgICAgICBub3Rlcy5hcHBlbmQoZiJyZXZlcnNlOiB7cmV2fSIpCiAgICAgICAgZm9yIG0gaW4gcmVfYnl0ZXMuZmluZGl0ZXIobGluZSk6CiAgICAgICAgICAgIHJlcyA9IGRlY29kZV9ieXRlX2FycmF5KG0uZ3JvdXAoMSkpCiAgICAgICAgICAgIGlmIHJlczoKICAgICAgICAgICAgICAgIG5vdGVzLmFwcGVuZChmIntyZXNbMF19OiB7cmVzWzFdfSIpCiAgICAgICAgZm9yIG0gaW4gcmVfc3RyLmZpbmRpdGVyKGxpbmUpOgogICAgICAgICAgICBsaXQgPSBtLmdyb3VwKDEpCiAgICAgICAgICAgIHUgPSBkZWNvZGVfdW5pY29kZV9lc2NhcGVzKGxpdCkKICAgICAgICAgICAgaWYgdToKICAgICAgICAgICAgICAgIG5vdGVzLmFwcGVuZChmInVuaWNvZGU6IHt1fSIpCiAgICAgICAgICAgICAgICBjb250aW51ZQogICAgICAgICAgICBiID0gZGVjb2RlX2Jhc2U2NF9zdHIobGl0KQogICAgICAgICAgICBpZiBiOgogICAgICAgICAgICAgICAgbm90ZXMuYXBwZW5kKGYiYmFzZTY0OiB7Yn0iKQogICAgICAgICAgICAgICAgY29udGludWUKICAgICAgICAgICAgaCA9IGRlY29kZV9oZXhfc3RyKGxpdCkKICAgICAgICAgICAgaWYgaDoKICAgICAgICAgICAgICAgIG5vdGVzLmFwcGVuZChmImhleDoge2h9IikKCiAgICAgICAgaWYgbm90ZXMgYW5kICIvKiDop6Plr4Y6IiBub3QgaW4gbGluZToKICAgICAgICAgICAgam9pbmVkID0gIiB8ICIuam9pbihub3Rlc1s6M10pLnJlcGxhY2UoIiovIiwgIiogLyIpCiAgICAgICAgICAgIHN0cmlwcGVkID0gbGluZS5yc3RyaXAoJ1xyXG4nKQogICAgICAgICAgICBlb2wgPSBsaW5lW2xlbihzdHJpcHBlZCk6XQogICAgICAgICAgICBsaW5lID0gZiJ7c3RyaXBwZWR9IC8qIOino+Wvhjoge2pvaW5lZH0gKi97ZW9sfSIKICAgICAgICAgICAgY2hhbmdlZCA9IFRydWUKICAgICAgICAgICAgZm9yIG4gaW4gbm90ZXM6CiAgICAgICAgICAgICAgICBzdW1tYXJ5LmFwcGVuZChmIntyZWxfcGF0aH06e2lkeH0gLT4ge259IikKICAgICAgICBuZXdfbGluZXMuYXBwZW5kKGxpbmUpCgogICAgaWYgY2hhbmdlZDoKICAgICAgICB0cnk6CiAgICAgICAgICAgIHdpdGggb3BlbihmcGF0aCwgJ3cnLCBlbmNvZGluZz0ndXRmLTgnKSBhcyBmOgogICAgICAgICAgICAgICAgZi53cml0ZWxpbmVzKG5ld19saW5lcykKICAgICAgICBleGNlcHQgRXhjZXB0aW9uOgogICAgICAgICAgICBwYXNzCgpkZWYgbWFpbigpOgogICAgaWYgbGVuKHN5cy5hcmd2KSA8IDM6CiAgICAgICAgcmV0dXJuCiAgICBzcmNfZGlyLCBvdXRfdHh0ID0gc3lzLmFyZ3ZbMV0sIHN5cy5hcmd2WzJdCiAgICBpZiBub3Qgb3MucGF0aC5pc2RpcihzcmNfZGlyKToKICAgICAgICByZXR1cm4KICAgIHN1bW1hcnkgPSBbXQogICAgZm9yIHJvb3QsIF8sIGZpbGVzIGluIG9zLndhbGsoc3JjX2Rpcik6CiAgICAgICAgZm9yIGZuIGluIGZpbGVzOgogICAgICAgICAgICBpZiBmbi5lbmRzd2l0aCgoJy5qYXZhJywgJy5rdCcpKToKICAgICAgICAgICAgICAgIGZwID0gb3MucGF0aC5qb2luKHJvb3QsIGZuKQogICAgICAgICAgICAgICAgcmVsID0gb3MucGF0aC5yZWxwYXRoKGZwLCBzcmNfZGlyKQogICAgICAgICAgICAgICAgcHJvY2Vzc19maWxlKGZwLCByZWwsIHN1bW1hcnkpCiAgICB3aXRoIG9wZW4ob3V0X3R4dCwgJ3cnLCBlbmNvZGluZz0ndXRmLTgnKSBhcyBmOgogICAgICAgIGYud3JpdGUoZiJTROeuoeeQhuWZqOS6keerr+mdmeaAgeWtl+espuS4suino+Wvhuaxh+aAu++8iOWFsSB7bGVuKHN1bW1hcnkpfSDmnaHvvIlcbiIpCiAgICAgICAgZi53cml0ZSgiPSIgKiA2MCArICJcbiIpCiAgICAgICAgZm9yIGl0ZW0gaW4gc3VtbWFyeVs6NTAwMF06CiAgICAgICAgICAgIGYud3JpdGUoaXRlbSArICJcbiIpCgppZiBfX25hbWVfXyA9PSAnX19tYWluX18nOgogICAgbWFpbigpCg==' | base64 -d > /tmp/str_decode.py
            python3 /tmp/str_decode.py "${'$'}out_dir/sources" "${'$'}out_dir/字符串解密汇总.txt" || true
            mkdir -p "${'$'}out_dir/signature"
            unzip -q -o "${'$'}target_apk" "META-INF/*" -d "${'$'}out_dir/signature" || true

            (cd work_out && zip -q -r "../work_zips/${'$'}{base}-1完整全量包.zip" "${'$'}{base}_源码工程")
            if [ -f "${'$'}out_dir/字符串解密汇总.txt" ]; then
              cp "${'$'}out_dir/字符串解密汇总.txt" "${'$'}slim_dir/"
            fi

            if [ -f "${'$'}out_dir/resources/AndroidManifest.xml" ]; then
              mkdir -p "${'$'}slim_dir/resources"
              cp "${'$'}out_dir/resources/AndroidManifest.xml" "${'$'}slim_dir/resources/"
            fi
            for res_sub in "${'$'}out_dir"/resources/res/layout* "${'$'}out_dir"/resources/res/values*; do
              if [ -d "${'$'}res_sub" ]; then
                mkdir -p "${'$'}slim_dir/resources/res"
                cp -r "${'$'}res_sub" "${'$'}slim_dir/resources/res/"
              fi
            done
            if [ -d "${'$'}out_dir/sources" ]; then
              mkdir -p "${'$'}slim_dir/sources"
              (
                cd "${'$'}out_dir/sources"
                find . -type f \( -name "*.java" -o -name "*.kt" \) \
                  ! -path "./androidx/*" \
                  ! -path "./android/support/*" \
                  ! -path "./kotlin/*" \
                  ! -path "./kotlinx/*" \
                  ! -path "./com/google/*" \
                  ! -path "./com/android/*" \
                  ! -path "./okhttp3/*" \
                  ! -path "./okio/*" \
                  ! -path "./retrofit2/*" \
                  ! -path "./com/bumptech/*" \
                  ! -path "./io/reactivex/*" \
                  ! -path "./org/apache/*" \
                  ! -path "./org/json/*" \
                  ! -path "./org/intellij/*" \
                  ! -path "./org/jetbrains/*" \
                  ! -path "./jadx/*" \
                  ! -path "./antlr/*" \
                  ! -path "./org/eclipse/*" \
                  ! -path "./com/squareup/*" \
                  ! -path "./com/facebook/*" \
                  ! -path "./dalvik/*" \
                  ! -path "./java/*" \
                  ! -path "./javax/*" \
                  ! -path "./sun/*" \
                  -exec cp --parents -t "../../../${'$'}slim_dir/sources" {} +
              ) || true
            fi

            slim_zip="../work_zips/${'$'}{base}-2AI专用精简包.zip"
            (cd work_out && zip -q -r "${'$'}slim_zip" "${'$'}{base}_AI精简源码")
            slim_size=${'$'}(stat -c%s "work_zips/${'$'}{base}-2AI专用精简包.zip" 2>/dev/null || echo 0)
            if [ "${'$'}slim_size" -gt 39845888 ]; then
              (cd work_zips && zip -q -s 35m "${'$'}{base}-2AI专用精简包_分卷.zip" "${'$'}{base}-2AI专用精简包.zip" && rm -f "${'$'}{base}-2AI专用精简包.zip")
            fi
            echo "APK_BASE=${'$'}base" >> "${'$'}GITHUB_ENV"
          done

      - name: 上传 1完整全量包（可单独下载）
        uses: actions/upload-artifact@v4
        with:
          name: ${'$'}{{ env.APK_BASE }}-1完整全量包
          path: work_zips/*-1完整全量包.zip
          retention-days: 7

      - name: 上传 2AI专用精简包（可单独下载）
        uses: actions/upload-artifact@v4
        with:
          name: ${'$'}{{ env.APK_BASE }}-2AI专用精简包
          path: work_zips/*-2AI专用精简包*
          retention-days: 7
""".trimIndent() + "\n"


    /**
     * 将软件内置的通用 GitHub 云端拆包模板直接导出成 .zip 到指定目录，
     * 方便用户手动上传到任意 GitHub 仓库或分享给他人使用。
     */
    fun exportBuiltinTemplateZip(outDir: File): File {
        if (!outDir.exists()) outDir.mkdirs()
        val zipFile = File(outDir, "GitHub云端拆包模板.zip")
        java.util.zip.ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            fun addText(entryName: String, content: String) {
                zos.putNextEntry(java.util.zip.ZipEntry(entryName))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addText(".github/workflows/decompile-apk.yml", WORKFLOW_YML)
            addText("input_apk/把APK放进这里再上传.txt", "把任意需要拆包的 .apk 安装包放到这个 input_apk 文件夹里，然后上传到 GitHub 即可自动开始云端拆包。\n")
            addText("使用说明.txt", """
                |SD管理器 · 内置通用云端拆包模板使用说明
                |====================================
                |1. 推荐用法（最简单）：直接在 SD管理器 首页点右上角「☁️ 云拆」，粘贴一次 GitHub 令牌，软件会自动帮你建好仓库并自动套用本模板，无需手动上传本文件。
                |2. 手动用法：把本压缩包解压后，全部文件上传到你的 GitHub 仓库根目录；之后只要把任意 .apk 放进 input_apk/ 文件夹并上传，GitHub 就会自动拆出「1完整全量包」和「2AI专用精简包」两份独立结果包。
                |""".trimMargin())
        }
        return zipFile
    }

    data class RepoItem(
        val name: String,
        val isPrivate: Boolean,
        val defaultBranch: String
    )

    fun listUserRepos(rawToken: String): Pair<String, List<RepoItem>> {
        val token = rawToken.trim()
        require(token.isNotBlank()) { "令牌不能为空" }
        val userRes = apiRequest("GET", "https://api.github.com/user", token)
        if (userRes.first == 401) throw IllegalStateException("令牌无效或已过期")
        if (userRes.first !in 200..299) throw IllegalStateException("获取账号失败 (${userRes.first})")
        val owner = JSONObject(userRes.second).optString("login", "").trim()
        val reposRes = apiRequest("GET", "https://api.github.com/user/repos?sort=updated&per_page=50&affiliation=owner", token)
        val list = mutableListOf<RepoItem>()
        if (reposRes.first in 200..299) {
            val arr = org.json.JSONArray(reposRes.second)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    RepoItem(
                        name = obj.optString("name"),
                        isPrivate = obj.optBoolean("private", true),
                        defaultBranch = obj.optString("default_branch", "main").ifBlank { "main" }
                    )
                )
            }
        }
        return owner to list
    }

    fun createPrivateRepo(rawToken: String, repoName: String): RepoItem {
        val token = rawToken.trim()
        val name = repoName.trim()
        require(name.isNotBlank()) { "仓库名不能为空" }
        val body = JSONObject().apply {
            put("name", name)
            put("private", true)
            put("auto_init", true)
            put("description", "SD管理器云端拆包私密仓库")
        }
        val res = apiRequest("POST", "https://api.github.com/user/repos", token, body.toString())
        if (res.first !in 200..299) {
            throw IllegalStateException(explainGitHubError(res.first, res.second, "新建仓库", "仓库读写 (repo / Administration)"))
        }
        val obj = JSONObject(res.second)
        return RepoItem(
            name = obj.optString("name", name),
            isPrivate = obj.optBoolean("private", true),
            defaultBranch = obj.optString("default_branch", "main").ifBlank { "main" }
        )
    }

    fun deleteRepo(rawToken: String, owner: String, repoName: String) {
        val res = apiRequest("DELETE", "https://api.github.com/repos/${owner.trim()}/${repoName.trim()}", rawToken.trim())
        if (res.first == 403) {
            throw IllegalStateException("删除失败：当前令牌缺少 delete_repo（删仓）权限，请点“一键生成令牌”重新生成即可")
        }
        if (res.first !in 200..299) {
            throw IllegalStateException("删仓失败 (${res.first})：${res.second.take(150)}")
        }
    }

    fun autoSetupWithToken(rawToken: String): CloudConfig {
        val token = rawToken.trim()
        require(token.isNotBlank()) { "令牌不能为空" }
        val userRes = apiRequest("GET", "https://api.github.com/user", token)
        if (userRes.first == 401) {
            throw IllegalStateException("令牌无效或已过期，请重新生成或复制")
        }
        if (userRes.first !in 200..299) {
            throw IllegalStateException("连接 GitHub 失败 (${userRes.first})")
        }
        val owner = JSONObject(userRes.second).optString("login", "").trim()
        require(owner.isNotBlank()) { "无法自动获取 GitHub 用户名" }

        // 自动查找已有拆包仓库，找不到则自动创建一个私密仓库
        val reposRes = apiRequest("GET", "https://api.github.com/user/repos?sort=updated&per_page=30&affiliation=owner", token)
        var pickedRepo = ""
        var pickedBranch = "main"
        if (reposRes.first in 200..299) {
            val arr = org.json.JSONArray(reposRes.second)
            val preferredNames = listOf("sd-cloud-unpack", "apk-unpack")
            for (pref in preferredNames) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (obj.optString("name").equals(pref, ignoreCase = true)) {
                        pickedRepo = obj.optString("name")
                        pickedBranch = obj.optString("default_branch", "main").ifBlank { "main" }
                        break
                    }
                }
                if (pickedRepo.isNotBlank()) break
            }
            if (pickedRepo.isBlank()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val name = obj.optString("name")
                    val br = obj.optString("default_branch", "main").ifBlank { "main" }
                    val chk = apiRequest("GET", "https://api.github.com/repos/$owner/$name/contents/$WORKFLOW_PATH?ref=$br", token)
                    if (chk.first in 200..299) {
                        pickedRepo = name
                        pickedBranch = br
                        break
                    }
                }
            }
        }

        if (pickedRepo.isBlank()) {
            val createBody = JSONObject().apply {
                put("name", "sd-cloud-unpack")
                put("private", true)
                put("auto_init", true)
                put("description", "SD管理器自动创建的云端拆包私密仓库")
            }
            val cRes = apiRequest("POST", "https://api.github.com/user/repos", token, createBody.toString())
            if (cRes.first in 200..299) {
                val cObj = JSONObject(cRes.second)
                pickedRepo = cObj.optString("name", "sd-cloud-unpack")
                pickedBranch = cObj.optString("default_branch", "main").ifBlank { "main" }
            } else {
                throw IllegalStateException(explainGitHubError(cRes.first, cRes.second, "自动新建云端仓库", "仓库读写 (repo / Administration)"))
            }
        }

        return CloudConfig(token = token, owner = owner, repo = pickedRepo, branch = pickedBranch)
    }

    data class CloudArtifactItem(
        val id: Long,
        val runId: Long,
        val name: String,
        val sizeBytes: Long,
        val createdAt: String,
        val downloadUrl: String,
        val expired: Boolean
    )

    data class CloudTaskGroup(
        val runId: Long,
        val taskTitle: String,
        val createdAt: String,
        val items: List<CloudArtifactItem>
    )

    fun listCloudArtifacts(config: CloudConfig): List<CloudArtifactItem> {
        val token = config.token.trim()
        val owner = config.owner.trim()
        val repo = config.repo.trim()
        require(token.isNotBlank() && owner.isNotBlank() && repo.isNotBlank()) {
            "请先绑定 GitHub 账号与仓库"
        }
        val res = apiRequest(
            "GET",
            "https://api.github.com/repos/$owner/$repo/actions/artifacts?per_page=40",
            token
        )
        if (res.first !in 200..299) {
            throw IllegalStateException(explainGitHubError(res.first, res.second, "读取云端下载区", "Actions 读取 (repo / Actions)"))
        }
        val arr = JSONObject(res.second).optJSONArray("artifacts") ?: return emptyList()
        val list = mutableListOf<CloudArtifactItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val runId = obj.optJSONObject("workflow_run")?.optLong("id", 0L) ?: 0L
            list.add(
                CloudArtifactItem(
                    id = obj.optLong("id", 0L),
                    runId = runId,
                    name = obj.optString("name", "未命名结果包"),
                    sizeBytes = obj.optLong("size_in_bytes", 0L),
                    createdAt = formatUtcToLocal(obj.optString("created_at", "")),
                    downloadUrl = obj.optString("archive_download_url", ""),
                    expired = obj.optBoolean("expired", false)
                )
            )
        }
        return list
    }

    fun listCloudTaskGroups(config: CloudConfig): List<CloudTaskGroup> {
        val items = listCloudArtifacts(config)
        if (items.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<CloudArtifactItem>>()
        for (item in items) {
            val cleanBase = item.name
                .removeSuffix("-1完整全量包")
                .removeSuffix("-2AI专用精简包")
                .ifBlank { item.name }
            val runKey = if (item.runId > 0L) item.runId.toString() else item.id.toString()
            val key = "$runKey::$cleanBase"
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        return grouped.entries.map { (_, groupItems) ->
            val rawName = groupItems.first().name
            val cleanTitle = rawName
                .removeSuffix("-1完整全量包")
                .removeSuffix("-2AI专用精简包")
                .ifBlank { rawName }
            CloudTaskGroup(
                runId = groupItems.first().runId,
                taskTitle = cleanTitle,
                createdAt = groupItems.first().createdAt,
                items = groupItems.sortedBy { it.name }
            )
        }
    }

    fun deleteCloudArtifact(token: String, owner: String, repo: String, artifactId: Long) {
        val t = token.trim()
        val o = owner.trim()
        val r = repo.trim()
        val url = "https://api.github.com/repos/$o/$r/actions/artifacts/$artifactId"
        val res = apiRequest("DELETE", url, t)
        if (res.first in 200..299) return
        if (res.first == 404) {
            val check = apiRequest("GET", url, t)
            if (check.first == 404) {
                // 云端已经不存在或已自动清理，直接视为删除成功
                return
            }
            throw IllegalStateException("当前令牌缺少删除权限（你用的是精细令牌），请去「一键绑定 -> 点此去 GitHub 一键生成令牌」重新生成一次即可删除")
        }
        if (res.first == 403) {
            throw IllegalStateException("当前令牌没有删除权限，请重新生成一次令牌即可删除")
        }
        throw IllegalStateException("删除失败 (${res.first})，请稍后刷新重试")
    }


    fun formatUtcToLocal(isoUtc: String): String {
        if (isoUtc.isBlank()) return ""
        return runCatching {
            val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val date = parser.parse(isoUtc.trim()) ?: return isoUtc
            val out = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).apply {
                timeZone = java.util.TimeZone.getDefault()
            }
            out.format(date)
        }.getOrDefault(isoUtc.replace("T", " ").replace("Z", ""))
    }

    fun getTokenExpirationInfo(rawToken: String): String {
        val token = rawToken.trim()
        if (token.isBlank()) return "未绑定令牌"
        return runCatching {
            val conn = (URL("https://api.github.com/user").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
            }
            val code = conn.responseCode
            val expHeader = conn.getHeaderField("GitHub-Authentication-Token-Expiration")?.trim().orEmpty()
            conn.disconnect()
            if (code == 401) return@runCatching "令牌已失效或已过期，请重新生成"
            if (code !in 200..299) return@runCatching "暂无法查询剩余时间 ($code)"
            if (expHeader.isBlank()) return@runCatching "永久有效（未设置过期时间）"

            // 格式通常为 "2027-01-14 06:00:00 UTC" 或 ISO8601
            val parsers = listOf(
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", java.util.Locale.US),
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US),
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
            )
            var expDate: java.util.Date? = null
            for (p in parsers) {
                p.timeZone = java.util.TimeZone.getTimeZone("UTC")
                expDate = runCatching { p.parse(expHeader) }.getOrNull()
                if (expDate != null) break
            }
            if (expDate == null) return@runCatching "到期时间：$expHeader"
            val diffMs = expDate.time - System.currentTimeMillis()
            val localFmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).apply {
                timeZone = java.util.TimeZone.getDefault()
            }.format(expDate)
            if (diffMs <= 0L) {
                "已过期（$localFmt）"
            } else {
                val days = diffMs / (24L * 3600L * 1000L)
                val hours = (diffMs % (24L * 3600L * 1000L)) / (3600L * 1000L)
                "还剩 ${days} 天 ${hours} 小时（到期：$localFmt）"
            }
        }.getOrElse { "暂无法连接 GitHub 查询剩余时间" }
    }

    data class InnerArtifactEntry(
        val entryName: String,
        val displayName: String,
        val sizeBytes: Long
    )

    fun downloadArtifactTempZip(
        token: String,
        downloadUrl: String,
        tempDir: File
    ): Pair<File, List<InnerArtifactEntry>> {
        require(downloadUrl.isNotBlank()) { "下载地址为空" }
        if (!tempDir.exists()) tempDir.mkdirs()
        val tempZip = File(tempDir, "cloud_dl_${System.currentTimeMillis()}.zip")
        downloadDirectWithRedirect(token.trim(), downloadUrl, tempZip)
        val entries = mutableListOf<InnerArtifactEntry>()
        java.util.zip.ZipFile(tempZip).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                if (!e.isDirectory) {
                    entries.add(
                        InnerArtifactEntry(
                            entryName = e.name,
                            displayName = File(e.name).name,
                            sizeBytes = e.size.coerceAtLeast(0L)
                        )
                    )
                }
            }
        }
        return tempZip to entries
    }

    fun extractSelectedFromArtifactZip(
        tempZip: File,
        selectedEntryNames: Set<String>?,
        outputDir: File
    ): List<File> {
        if (!outputDir.exists()) outputDir.mkdirs()
        val extracted = mutableListOf<File>()
        try {
            java.util.zip.ZipFile(tempZip).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (e.isDirectory) continue
                    if (selectedEntryNames != null && e.name !in selectedEntryNames) continue
                    val dest = File(outputDir, File(e.name).name)
                    zf.getInputStream(e).use { inp ->
                        FileOutputStream(dest).use { out -> inp.copyTo(out) }
                    }
                    extracted.add(dest)
                }
            }
        } finally {
            runCatching { tempZip.delete() }
        }
        return extracted
    }

    fun downloadCloudArtifactToDir(
        token: String,
        downloadUrl: String,
        outputDir: File
    ): List<File> {
        require(downloadUrl.isNotBlank()) { "下载地址为空" }
        outputDir.mkdirs()
        val outerTempZip = File(outputDir, ".cloud_artifact_${System.currentTimeMillis()}.zip")
        try {
            downloadDirectWithRedirect(token.trim(), downloadUrl, outerTempZip)
            val extractedFiles = mutableListOf<File>()
            ZipInputStream(FileInputStream(outerTempZip)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val entryName = File(entry.name).name
                        val dest = File(outputDir, entryName)
                        FileOutputStream(dest).use { out ->
                            zis.copyTo(out)
                        }
                        extractedFiles.add(dest)
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            return extractedFiles
        } finally {
            runCatching { outerTempZip.delete() }
        }
    }

    private fun downloadDirectWithRedirect(token: String, dlUrl: String, outFile: File) {
        val conn1 = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
        }
        val code1 = conn1.responseCode
        val redirectUrl = conn1.getHeaderField("Location")
        if (code1 in 300..399 && !redirectUrl.isNullOrBlank()) {
            conn1.disconnect()
            val conn2 = (URL(redirectUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 300_000
            }
            if (conn2.responseCode !in 200..299) {
                throw IllegalStateException("下载结果包失败 (${conn2.responseCode})")
            }
            conn2.inputStream.use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out) }
            }
            conn2.disconnect()
        } else if (code1 in 200..299) {
            conn1.inputStream.use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out) }
            }
            conn1.disconnect()
        } else {
            conn1.disconnect()
            throw IllegalStateException("请求下载结果包失败 ($code1)")
        }
    }

    fun exportViaCloud(
        apkFile: File,
        outputDir: File,
        config: CloudConfig,
        autoDownload: Boolean = false,
        controller: ApkSourceExporter.ExportController? = null,
        onDetailLog: ((String, Boolean) -> Unit)? = null,
        onProgress: (Int, String) -> Unit
    ): CloudExportResult {
        require(apkFile.isFile) { "安装包不存在：${apkFile.name}" }
        val maxMb = 1900L * 1024L * 1024L
        require(apkFile.length() <= maxMb) {
            "安装包超过 1.9GB（当前 ${apkFile.length() / (1024 * 1024)}MB）"
        }
        val token = config.token.trim()
        val owner = config.owner.trim()
        val repo = config.repo.trim()
        require(token.isNotBlank() && owner.isNotBlank() && repo.isNotBlank()) {
            "请先配置 GitHub 令牌与仓库名"
        }

        val defaultBranch = resolveDefaultBranch(token, owner, repo, config.branch)
        onDetailLog?.invoke("☁️ 已连接云端仓库：$owner/$repo (分支 $defaultBranch)", false)
        onProgress(5, "正在检查云端拆包脚本...")
        controller?.awaitIfPaused()

        // 1. 确保云端仓库已安装最新版双包拆解脚本
        ensureWorkflowInstalled(token, owner, repo, defaultBranch, onDetailLog)
        onProgress(14, "正在流式上传 ${apkFile.name} 到云端...")
        onDetailLog?.invoke("第 1 步：正在上传 ${apkFile.name} (${apkFile.length() / (1024 * 1024)}MB)...", false)
        controller?.awaitIfPaused()

        // 2. 通过 GitHub Release 通道直接流式上传二进制安装包（突破 25MB 限制，支持最大 2GB）
        val safeName = apkFile.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        val uploadStartMs = System.currentTimeMillis()
        val (releaseId, assetId) = uploadApkViaRelease(
            token, owner, repo, defaultBranch, safeName, apkFile, controller, onDetailLog
        ) { pct, uploadedMb, totalMb ->
            onProgress(14 + (pct * 17 / 100), "正在上传 ${apkFile.name} (${uploadedMb}/${totalMb}MB · $pct%)...")
        }
        onDetailLog?.invoke("第 1 步完成：安装包已高速传至云端，正在唤醒云端电脑...", false)
        onProgress(32, "安装包已上传，正在唤醒 GitHub 云端电脑...")
        triggerWorkflowDispatch(token, owner, repo, defaultBranch, assetId, safeName)

        var runId = 0L
        var runUrl = ""
        try {
            // 3. 轮询等待云端任务出现并完成
            val maxWaitMs = 15L * 60L * 1000L
            while (System.currentTimeMillis() - uploadStartMs < maxWaitMs) {
                if (controller?.isCancelled == true) throw CancellationException("已取消云端导出")
                controller?.awaitIfPaused()

                val runObj = findLatestWorkflowRun(token, owner, repo, uploadStartMs - 15_000L)
                if (runObj != null) {
                    runId = runObj.optLong("id", 0L)
                    runUrl = runObj.optString("html_url", "")
                    val status = runObj.optString("status", "")
                    val conclusion = runObj.optString("conclusion", "")

                    when (status) {
                        "queued", "waiting", "pending" -> {
                            onProgress(38, "云端电脑正在排队分配中...")
                        }
                        "in_progress" -> {
                            val jobPct = inspectActiveStepProgress(token, owner, repo, runId, onDetailLog)
                            onProgress(jobPct.coerceIn(42, 84), "云端 6G 大内存电脑正在全力拆解中...")
                        }
                        "completed" -> {
                            if (conclusion == "success") {
                                onDetailLog?.invoke("第 2 步完成：云端拆解成功！", false)
                                onProgress(88, "云端拆解完成，正在下载结果压缩包...")
                                break
                            } else {
                                throw IllegalStateException("云端拆解失败（结果：$conclusion），请点开任务链接查看：$runUrl")
                            }
                        }
                    }
                }
                Thread.sleep(4000L)
            }
            if (runId == 0L) {
                throw IllegalStateException("等待云端任务超时，请检查仓库 Actions 权限是否开启")
            }

            if (!autoDownload) {
                onDetailLog?.invoke("✅ 云端拆解完成！结果已存入「云端下载区」，可随时手动下载或删除", false)
                onProgress(100, "云端拆解完成！请在「下载区」手动下载")
                return CloudExportResult(primaryFile = outputDir, outputFiles = emptyList(), runUrl = runUrl)
            }

            // 4. 手动或指定自动下载时拉取并拆开产物包
            outputDir.mkdirs()
            val outerTempZip = File(outputDir, ".cloud_artifact_${System.currentTimeMillis()}.zip")
            downloadArtifactZip(token, owner, repo, runId, outerTempZip)
            onDetailLog?.invoke("第 3 步：已拉回结果压缩包，正在整理输出文件...", false)
            onProgress(95, "正在整理「完整包」与「AI精简包」...")

            val extractedFiles = mutableListOf<File>()
            ZipInputStream(FileInputStream(outerTempZip)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val entryName = File(entry.name).name
                        val dest = File(outputDir, entryName)
                        FileOutputStream(dest).use { out ->
                            zis.copyTo(out)
                        }
                        extractedFiles.add(dest)
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            outerTempZip.delete()

            val primary = extractedFiles.firstOrNull { it.name.contains("AI专用精简包") }
                ?: extractedFiles.firstOrNull()
                ?: throw IllegalStateException("云端结果包内未找到可用文件")

            onDetailLog?.invoke("第 4 步完成：已保存 ${extractedFiles.size} 个结果文件到当前目录", false)
            onProgress(100, "云端导出完成！")
            return CloudExportResult(primaryFile = primary, outputFiles = extractedFiles, runUrl = runUrl)
        } finally {
            // 5. 自动清理云端临时 Release 附件，保持仓库干干净净
            runCatching {
                deleteRelease(token, owner, repo, releaseId)
                onDetailLog?.invoke("已自动清理云端临时安装包", false)
            }
        }
    }

    private fun resolveDefaultBranch(token: String, owner: String, repo: String, fallback: String): String {
        val res = apiRequest("GET", "https://api.github.com/repos/$owner/$repo", token)
        if (res.first in 200..299) {
            val branch = JSONObject(res.second).optString("default_branch", "")
            if (branch.isNotBlank()) return branch
        } else if (res.first == 401) {
            throw IllegalStateException("GitHub 令牌无效或已过期，请检查令牌配置")
        } else if (res.first == 404) {
            throw IllegalStateException("找不到仓库 $owner/$repo，请确认仓库名正确且令牌有 repo 权限")
        }
        return fallback.ifBlank { "main" }
    }

    private fun ensureWorkflowInstalled(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        onDetailLog: ((String, Boolean) -> Unit)?
    ) {
        val url = "https://api.github.com/repos/$owner/$repo/contents/$WORKFLOW_PATH?ref=$branch"
        val check = apiRequest("GET", url, token)
        var existingSha: String? = null
        if (check.first in 200..299) {
            val obj = JSONObject(check.second)
            existingSha = obj.optString("sha", "")
            val rawB64 = obj.optString("content", "").replace("\n", "")
            val currentText = runCatching {
                String(Base64.getDecoder().decode(rawB64), Charsets.UTF_8)
            }.getOrDefault("")
            if (currentText.trim() == WORKFLOW_YML.trim()) {
                return
            }
        }
        onDetailLog?.invoke("正在为仓库自动安装/更新云端拆包脚本...", false)
        val b64 = Base64.getEncoder().encodeToString(WORKFLOW_YML.toByteArray(Charsets.UTF_8))
        val body = JSONObject().apply {
            put("message", "安装/更新云端双包拆解脚本")
            put("content", b64)
            put("branch", branch)
            if (!existingSha.isNullOrBlank()) put("sha", existingSha)
        }
        val putRes = apiRequest(
            "PUT",
            "https://api.github.com/repos/$owner/$repo/contents/$WORKFLOW_PATH",
            token,
            body.toString()
        )
        if (putRes.first !in 200..299) {
            throw IllegalStateException(explainGitHubError(putRes.first, putRes.second, "写入内置拆包模板", "工作流与内容写入 (workflow + Contents)"))
        }
    }

    private fun uploadApkViaRelease(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        safeName: String,
        apkFile: File,
        controller: ApkSourceExporter.ExportController? = null,
        onDetailLog: ((String, Boolean) -> Unit)? = null,
        onUploadProgress: ((Int, Long, Long) -> Unit)? = null
    ): Pair<Long, Long> {
        val totalBytes = apkFile.length().coerceAtLeast(1L)
        val totalMb = (totalBytes / (1024L * 1024L)).coerceAtLeast(1L)
        val maxAttempts = 3
        var lastErr: Exception? = null

        for (attempt in 1..maxAttempts) {
            if (controller?.isCancelled == true) throw CancellationException("已取消云端导出")
            controller?.awaitIfPaused()
            if (attempt > 1) {
                onDetailLog?.invoke("网络波动，正在第 $attempt/$maxAttempts 次重连上传 ${apkFile.name}...", false)
                Thread.sleep(2000L * attempt)
            }

            var releaseId = 0L
            try {
                val tag = "unpack-${System.currentTimeMillis()}"
                val relBody = JSONObject().apply {
                    put("tag_name", tag)
                    put("target_commitish", branch)
                    put("name", "临时云端拆包 $safeName")
                    put("prerelease", true)
                    put("draft", false)
                }
                val relRes = apiRequest("POST", "https://api.github.com/repos/$owner/$repo/releases", token, relBody.toString())
                if (relRes.first !in 200..299) {
                    throw IllegalStateException(explainGitHubError(relRes.first, relRes.second, "创建安装包传输通道", "仓库内容写入 (repo / Contents)"))
                }
                val relObj = JSONObject(relRes.second)
                releaseId = relObj.optLong("id", 0L)
                val rawUploadUrl = relObj.optString("upload_url", "").substringBefore("{")
                if (releaseId == 0L || rawUploadUrl.isBlank()) {
                    throw IllegalStateException("云端传输通道返回异常")
                }

                val encName = java.net.URLEncoder.encode(safeName, "UTF-8").replace("+", "%20")
                val uploadUrl = URL("$rawUploadUrl?name=$encName")
                val conn = (uploadUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 45_000
                    readTimeout = 600_000
                    setFixedLengthStreamingMode(apkFile.length())
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("Content-Type", "application/octet-stream")
                    setRequestProperty("Connection", "close")
                    setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
                }
                try {
                    var sent = 0L
                    var lastReportPct = -1
                    FileInputStream(apkFile).use { fis ->
                        conn.outputStream.use { out ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                if (controller?.isCancelled == true) throw CancellationException("已取消云端导出")
                                val n = fis.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                sent += n
                                val pct = ((sent * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct >= lastReportPct + 10 || pct == 100) {
                                    lastReportPct = pct
                                    val sentMb = sent / (1024L * 1024L)
                                    onUploadProgress?.invoke(pct, sentMb, totalMb)
                                }
                            }
                            out.flush()
                        }
                    }
                    val code = conn.responseCode
                    val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.readText().orEmpty()
                    if (code !in 200..299) {
                        throw IllegalStateException(explainGitHubError(code, respText, "上传安装包", "仓库内容写入 (repo / Contents)"))
                    }
                    val assetId = JSONObject(respText).optLong("id", 0L)
                    if (assetId == 0L) {
                        throw IllegalStateException("上传成功但未返回附件 ID")
                    }
                    return releaseId to assetId
                } finally {
                    conn.disconnect()
                }
            } catch (e: CancellationException) {
                if (releaseId > 0L) runCatching { deleteRelease(token, owner, repo, releaseId) }
                throw e
            } catch (e: Exception) {
                if (releaseId > 0L) runCatching { deleteRelease(token, owner, repo, releaseId) }
                lastErr = e
                val isNetworkRetryable = e is java.io.IOException ||
                    (e.message?.contains("connection abort", ignoreCase = true) == true) ||
                    (e.message?.contains("reset", ignoreCase = true) == true) ||
                    (e.message?.contains("timeout", ignoreCase = true) == true)
                if (!isNetworkRetryable || attempt == maxAttempts) {
                    if (isNetworkRetryable) {
                        throw IllegalStateException("上传安装包时网络连接中断（已重试 $attempt 次）：${e.message}。请保持屏幕常亮并检查网络或代理稳定性后重试。", e)
                    }
                    throw e
                }
            }
        }
        throw IllegalStateException("上传安装包失败：${lastErr?.message ?: "未知网络错误"}", lastErr)
    }

    private fun triggerWorkflowDispatch(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        assetId: Long,
        safeName: String
    ) {
        val inputs = JSONObject().apply {
            put("release_asset_id", assetId.toString())
            put("apk_name", safeName)
        }
        val body = JSONObject().apply {
            put("ref", branch)
            put("inputs", inputs)
        }
        var res = Pair(0, "")
        for (attempt in 0..2) {
            res = apiRequest(
                "POST",
                "https://api.github.com/repos/$owner/$repo/actions/workflows/decompile-apk.yml/dispatches",
                token,
                body.toString()
            )
            if (res.first in 200..299) return
            if ((res.first == 404 || res.first == 422) && attempt < 2) {
                Thread.sleep(2500L)
                continue
            }
            break
        }
        if (res.first == 422) {
            val detail = runCatching { JSONObject(res.second).optString("message", res.second) }
                .getOrDefault(res.second).take(200)
            throw IllegalStateException("触发云端拆包失败 (HTTP 422)：工作流模板可能刚更新尚未生效或参数校验未通过。请稍等几秒重试，或点「一键绑定」重新同步模板。详情：$detail")
        }
        throw IllegalStateException(explainGitHubError(res.first, res.second, "启动云端拆包电脑", "Actions 运行权限 (workflow / Actions 读写)"))
    }

    private fun deleteRelease(token: String, owner: String, repo: String, releaseId: Long) {
        if (releaseId <= 0L) return
        apiRequest("DELETE", "https://api.github.com/repos/$owner/$repo/releases/$releaseId", token)
    }

    private fun uploadApkStreaming(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        remotePath: String,
        apkFile: File
    ) {
        val checkUrl = "https://api.github.com/repos/$owner/$repo/contents/$remotePath?ref=$branch"
        val check = apiRequest("GET", checkUrl, token)
        val existingSha = if (check.first in 200..299) {
            JSONObject(check.second).optString("sha", "")
        } else ""

        val url = URL("https://api.github.com/repos/$owner/$repo/contents/$remotePath")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 180_000
            setChunkedStreamingMode(64 * 1024)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
        }

        conn.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("{\"message\":\"云端拆包上传 ${apkFile.name}\",\"branch\":\"$branch\",")
            if (existingSha.isNotBlank()) {
                writer.write("\"sha\":\"$existingSha\",")
            }
            writer.write("\"content\":\"")
            val encoder = Base64.getEncoder()
            val buf = ByteArray(48 * 1024) // 48KB 恰好是 3 的倍数，流式 Base64 无填充错位
            FileInputStream(apkFile).use { fis ->
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    val chunk = if (n == buf.size) buf else buf.copyOf(n)
                    writer.write(encoder.encodeToString(chunk))
                }
            }
            writer.write("\"}")
            writer.flush()
        }

        val code = conn.responseCode
        val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        if (code !in 200..299) {
            throw IllegalStateException(explainGitHubError(code, respText, "上传安装包", "仓库内容写入 (repo / Contents)"))
        }
    }

    private fun findLatestWorkflowRun(
        token: String,
        owner: String,
        repo: String,
        minCreatedAtMs: Long
    ): JSONObject? {
        val res = apiRequest(
            "GET",
            "https://api.github.com/repos/$owner/$repo/actions/workflows/decompile-apk.yml/runs?per_page=5",
            token
        )
        if (res.first !in 200..299) return null
        val runs = JSONObject(res.second).optJSONArray("workflow_runs") ?: return null
        for (i in 0 until runs.length()) {
            val r = runs.getJSONObject(i)
            val createdStr = r.optString("created_at", "")
            val createdMs = runCatching { java.time.Instant.parse(createdStr).toEpochMilli() }.getOrDefault(0L)
            if (createdMs >= minCreatedAtMs) return r
        }
        return if (runs.length() > 0) runs.getJSONObject(0) else null
    }

    private fun inspectActiveStepProgress(
        token: String,
        owner: String,
        repo: String,
        runId: Long,
        onDetailLog: ((String, Boolean) -> Unit)?
    ): Int {
        val res = apiRequest(
            "GET",
            "https://api.github.com/repos/$owner/$repo/actions/runs/$runId/jobs",
            token
        )
        if (res.first !in 200..299) return 50
        val jobs = JSONObject(res.second).optJSONArray("jobs") ?: return 50
        if (jobs.length() == 0) return 50
        val steps = jobs.getJSONObject(0).optJSONArray("steps") ?: return 50
        var activeName = ""
        var doneCount = 0
        for (i in 0 until steps.length()) {
            val st = steps.getJSONObject(i)
            val status = st.optString("status", "")
            if (status == "completed") doneCount++
            else if (status == "in_progress") activeName = st.optString("name", "")
        }
        if (activeName.isNotBlank()) {
            onDetailLog?.invoke("☁️ 云端当前步骤：$activeName", false)
        }
        return 42 + (doneCount * 40 / steps.length().coerceAtLeast(1))
    }

    private fun downloadArtifactZip(
        token: String,
        owner: String,
        repo: String,
        runId: Long,
        outFile: File
    ) {
        val res = apiRequest(
            "GET",
            "https://api.github.com/repos/$owner/$repo/actions/runs/$runId/artifacts",
            token
        )
        if (res.first !in 200..299) {
            throw IllegalStateException(explainGitHubError(res.first, res.second, "获取云端结果包列表", "Actions 读取 (repo / Actions)"))
        }
        val artifacts = JSONObject(res.second).optJSONArray("artifacts")
            ?: throw IllegalStateException("云端未返回任何产物")
        if (artifacts.length() == 0) {
            throw IllegalStateException("云端拆解未生成结果压缩包")
        }
        val dlUrl = artifacts.getJSONObject(0).optString("archive_download_url", "")
        if (dlUrl.isBlank()) throw IllegalStateException("结果包下载地址为空")

        // 第一跳带 Token 获取 302 临时签名直链，第二跳不带 Authorization 头直接下载
        val conn1 = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
        }
        val code1 = conn1.responseCode
        val redirectUrl = conn1.getHeaderField("Location")
        if (code1 in 300..399 && !redirectUrl.isNullOrBlank()) {
            conn1.disconnect()
            val conn2 = (URL(redirectUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 180_000
            }
            if (conn2.responseCode !in 200..299) {
                throw IllegalStateException("下载结果包失败 (${conn2.responseCode})")
            }
            conn2.inputStream.use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out) }
            }
            conn2.disconnect()
        } else if (code1 in 200..299) {
            conn1.inputStream.use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out) }
            }
            conn1.disconnect()
        } else {
            conn1.disconnect()
            throw IllegalStateException("请求下载结果包失败 ($code1)")
        }
    }

    private fun deleteRemoteFile(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        remotePath: String
    ) {
        val check = apiRequest("GET", "https://api.github.com/repos/$owner/$repo/contents/$remotePath?ref=$branch", token)
        if (check.first !in 200..299) return
        val sha = JSONObject(check.second).optString("sha", "")
        if (sha.isBlank()) return
        val body = JSONObject().apply {
            put("message", "自动清理临时安装包")
            put("sha", sha)
            put("branch", branch)
        }
        apiRequest("DELETE", "https://api.github.com/repos/$owner/$repo/contents/$remotePath", token, body.toString())
    }


    private fun explainGitHubError(
        code: Int,
        body: String,
        actionName: String,
        neededPerm: String
    ): String {
        val lower = body.lowercase()
        return when {
            code == 401 ->
                "$actionName 失败：GitHub 令牌无效或已过期，请重新生成令牌。"
            code == 403 && lower.contains("rate limit") ->
                "$actionName 失败：操作太频繁被 GitHub 暂时限流，请等 1 分钟再试。"
            code == 403 ->
                "$actionName 失败：当前令牌缺少「$neededPerm」权限。请去「一键绑定」重新生成一个完整授权的令牌（不会勾选可截图问 AI）。"
            code == 404 ->
                "$actionName 失败：找不到对应仓库/资源，或当前令牌没有「$neededPerm」权限。请检查令牌权限是否勾全。"
            code == 422 ->
                "$actionName 失败：仓库或名称冲突（$actionName 参数被拒绝），请换个仓库名或稍后重试。"
            code in 500..599 ->
                "$actionName 失败：GitHub 云端服务器临时异常 ($code)，请过半分钟再试。"
            else ->
                "$actionName 失败（状态 $code）：请检查手机网络，或确认令牌已开启「$neededPerm」权限。"
        }
    }

    private fun apiRequest(
        method: String,
        urlStr: String,
        token: String,
        jsonBody: String? = null
    ): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ShadiaoManager-CloudExporter")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        if (jsonBody != null) {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
    }
}
