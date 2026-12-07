package com.parmtech.tongchat;

import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

final class McpClient {
    private final URI endpoint;
    private final String token;
    private String version = "2025-11-25";
    private String session;
    private int id;

    McpClient(String url, String token) throws Exception {
        endpoint = URI.create(url.trim());
        if (!"https".equals(endpoint.getScheme()) || endpoint.getHost() == null || endpoint.getUserInfo() != null ||
                endpoint.getFragment() != null || token.matches("(?s).*\\s.*")) {
            throw new DirectRouter.Failure(400,"Enter an HTTPS MCP endpoint and a valid bearer token.");
        }
        this.token = token;
    }

    private void initialize() throws Exception {
        JSONObject result = rpc("initialize",new JSONObject().put("protocolVersion",version)
                .put("capabilities",new JSONObject()).put("clientInfo",new JSONObject().put("name","TONG Chat").put("version","0.3.0")),false);
        version = result.getString("protocolVersion");
        rpc("notifications/initialized",new JSONObject(),true);
    }

    JSONObject tools() throws Exception { initialize(); return rpc("tools/list",new JSONObject(),false); }

    JSONObject invoke(String tool, JSONObject args) throws Exception {
        initialize();
        return rpc("tools/call",new JSONObject().put("name",tool).put("arguments",args),false);
    }

    private JSONObject rpc(String method, JSONObject params, boolean notification) throws Exception {
        JSONObject request = new JSONObject().put("jsonrpc","2.0").put("method",method).put("params",params);
        int requestId = ++id;
        if (!notification) request.put("id",requestId);
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection = (HttpsURLConnection)endpoint.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(30000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept","application/json, text/event-stream");
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("MCP-Protocol-Version",version);
            if (!token.isEmpty()) connection.setRequestProperty("Authorization","Bearer " + token);
            if (session != null) connection.setRequestProperty("Mcp-Session-Id",session);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (var stream = connection.getOutputStream()) { stream.write(bytes); }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new DirectRouter.Failure(status,"MCP server returned HTTP " + status + ".");
            if (session == null) session = connection.getHeaderField("Mcp-Session-Id");
            if (notification) return new JSONObject();
            String type = connection.getContentType();
            try (var reader = new BufferedReader(new InputStreamReader(connection.getInputStream(),StandardCharsets.UTF_8))) {
                StringBuilder payload = new StringBuilder();
                String line;
                boolean events = type != null && type.startsWith("text/event-stream");
                while ((line = reader.readLine()) != null) {
                    if (payload.length() + line.length() > 1024 * 1024) break;
                    if (!events) payload.append(line);
                    else if (line.startsWith("data:")) payload.append(line.substring(5)).append('\n');
                    else if (line.isEmpty() && payload.length() > 0) {
                        JSONObject response = new JSONObject(payload.toString());
                        if (response.optInt("id",-1) == requestId) return result(response);
                        payload.setLength(0);
                    }
                }
                if (payload.length() > 0) return result(new JSONObject(payload.toString()));
            }
            throw new DirectRouter.Failure(502,"The MCP server returned no result.");
        } finally { connection.disconnect(); }
    }

    private JSONObject result(JSONObject response) throws Exception {
        if (response.has("error")) throw new DirectRouter.Failure(400,"The MCP server rejected the request.");
        return response.getJSONObject("result");
    }
}
