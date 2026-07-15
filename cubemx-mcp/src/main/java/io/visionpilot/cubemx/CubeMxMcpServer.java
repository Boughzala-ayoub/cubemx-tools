package io.visionpilot.cubemx;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP server for full headless control of STM32CubeMX via its scripting console
 * and .ioc files. Deterministic and token-cheap: an agent creates and configures
 * complete projects with a handful of text tool calls — no screenshots.
 *
 * <pre>
 * java -jar cubemx-mcp-&lt;version&gt;.jar [cubemx-install-dir]
 * </pre>
 * The install dir may also come from the CUBEMX_HOME environment variable.
 */
public final class CubeMxMcpServer {

    private static final Logger log = LoggerFactory.getLogger(CubeMxMcpServer.class);

    public static void main(String[] args) {
        CubeMx cubemx = new CubeMx(args.length > 0 ? args[0] : null);
        McpSyncServer server = McpServer.sync(new StdioServerTransportProvider(McpJsonDefaults.getMapper()))
                .serverInfo("cubemx", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(new CubeMxTools(cubemx).all().toArray(SyncToolSpecification[]::new))
                .build();
        log.info("CubeMX MCP server started (stdio), CubeMX at {}", cubemx.home());
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private CubeMxMcpServer() {
    }
}
