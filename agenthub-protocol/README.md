# AgentHub Protocol SDK

`com.agenthub:agenthub-protocol:0.1.0` 是 AgentHub 客户端与服务端之间的纯 Java 协议包。
它只描述线上数据，不包含 Spring、数据库、Redis、鉴权或业务服务实现。

包含：

- JSON-RPC 2.0 请求、成功响应、错误响应与通知信封
- 全部聊天方法名、标准错误码和 AgentHub 错误码
- 创建运行、订阅、客户端工具声明与工具回传参数
- `eventV1` 运行事件信封、事件类型和常用载荷 DTO
- UI 产物名称与支持的 schema 版本
- JSON Schema 和兼容性测试样例

## 使用

```xml
<dependency>
  <groupId>com.agenthub</groupId>
  <artifactId>agenthub-protocol</artifactId>
  <version>0.1.0</version>
</dependency>
```

```java
JsonRpcCodec codec = new JsonRpcCodec();
JsonRpcRequest request = codec.readRequest(json);
if (ChatRpcMethods.RUN_CREATE.equals(request.method())) {
    CreateRunParams params = codec.treeToValue(request.params(), CreateRunParams.class);
}
```

兼容规则：已有字段不改名、不改语义；只允许增加可选字段。破坏性变化必须提升协议主版本。
迁移期服务端同时发送 legacy `event` 与标准 `eventV1`，新客户端优先消费 `eventV1`。
