package demo;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;

@Component
public class ToolBean {
    @McpTool(name = "ping")
    public String ping() {
        return "pong";
    }

    public void deadOnComponent() {}
}
