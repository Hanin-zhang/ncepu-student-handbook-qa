# 只输出固定阶段名和耗时，避免把仓库地址或构建日志写入公开摘要。
BEGIN {
    print "### BuildKit 分阶段耗时"
    print ""
    print "| 阶段 | 结果 |"
    print "| --- | --- |"
}
function report(label, value) {
    print "| " label " | " value " |"
    found++
}
/^#[0-9]+ \[.*\] RUN / {
    if ($0 ~ /dependency:resolve|pip install|npm ci/) step[$1] = "安装依赖"
    else if ($0 ~ /mvn .*package|npm run build|grpc_tools.protoc/) step[$1] = "编译或生成代码"
    else if ($0 ~ /apt-get install/) step[$1] = "安装系统包"
}
/^#[0-9]+ (DONE|CACHED)/ && ($1 in step) {
    if ($2 == "CACHED") report(step[$1], "缓存命中")
    else if ($3 ~ /^[0-9.]+s$/) report(step[$1], $3)
    delete step[$1]
}
/^#[0-9]+ (exporting layers|pushing layers|pushing manifest )/ && $NF == "done" && $(NF-1) ~ /^[0-9.]+s$/ {
    if ($2 == "exporting") report("导出镜像层", $(NF-1))
    else if ($3 == "layers") report("推送镜像层", $(NF-1))
    else report("推送镜像清单", $(NF-1))
}
END {
    if (!found) report("无可用记录", "请查看构建日志")
    print "\n各阶段可能并行，仅显示 BuildKit 报告了用时或缓存命中的步骤。"
}
