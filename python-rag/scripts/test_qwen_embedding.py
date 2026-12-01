import os
import sys
import dashscope

# 读取环境变量
api_key = os.getenv("DASHSCOPE_API_KEY")
workspace_id = os.getenv("DASHSCOPE_WORKSPACE_ID")

if not api_key:
    sys.exit("错误：没有找到 DASHSCOPE_API_KEY")

if not workspace_id:
    sys.exit("错误：没有找到 DASHSCOPE_WORKSPACE_ID")

print("正在初始化阿里云百炼客户端...")

client = dashscope.Client(
    api_key=api_key,
    workspace=workspace_id,
    region="cn-beijing",
)

# 测试文本
texts = [
    "学生申请转专业需要满足什么条件？",
    "国家奖学金的评选标准是什么？",
]

print("正在调用 Qwen3.7 Embedding...")

try:
    response = client.embeddings.create(
        model="qwen3.7-text-embedding",
        input=texts,
        dimension=1024,
    )

    embeddings = response.embeddings

    print("\n========== API 调用成功 ==========")
    print("模型：qwen3.7-text-embedding")
    print("文本数量：", len(embeddings))

    for i, item in enumerate(embeddings):
        vector = item.embedding
        print(f"\n文本 {i + 1}：{texts[i]}")
        print("向量维度：", len(vector))
        print("前10个向量值：", vector[:10])

    usage = getattr(response, "usage", None)
    if usage:
        print("\nToken 用量：", getattr(usage, "total_tokens", "未提供"))

    print("\nQwen3.7 Embedding 测试完成！")

except Exception as e:
    print("\nAPI 调用失败：", type(e).__name__, str(e))
    raise
