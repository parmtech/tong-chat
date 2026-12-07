package com.parmtech.tongchat;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

final class VoiceTurn extends WebSocketListener {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build();
    private final boolean google;
    private final String model;
    private final String context;
    private final ByteArrayOutputStream audio = new ByteArrayOutputStream();
    private final StringBuilder transcript = new StringBuilder();
    private final CountDownLatch done = new CountDownLatch(1);
    private DirectRouter.Failure failure;

    private VoiceTurn(boolean google, String model, JSONArray messages) throws Exception {
        this.google=google; this.model=model;
        StringBuilder text=new StringBuilder("Continue this shared conversation. Respond to the final user message.\n");
        for (int i=0;i<messages.length();i++) {
            JSONObject message=messages.getJSONObject(i);
            text.append(message.getString("role")).append(": ").append(message.getString("content")).append('\n');
        }
        context=text.toString();
    }

    static JSONObject run(String provider,String model,String key,JSONArray messages) throws Exception {
        boolean google=provider.equals("gemini");
        VoiceTurn turn=new VoiceTurn(google,model,messages);
        Request.Builder request=new Request.Builder();
        if (google) request.url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
                .header("x-goog-api-key",key);
        else request.url("wss://api.openai.com/v1/realtime?model=" + model)
                .header("Authorization","Bearer " + key);
        WebSocket socket=CLIENT.newWebSocket(request.build(),turn);
        try {
            if (!turn.done.await(75,TimeUnit.SECONDS)) throw new DirectRouter.Failure(504,"The voice model timed out.");
            if (turn.failure != null) throw turn.failure;
            if (turn.transcript.length()==0 || turn.audio.size()==0)
                throw new DirectRouter.Failure(502,"The voice model returned no playable reply or transcript.");
            return new JSONObject().put("text",turn.transcript.toString()).put("audio",turn.wav());
        } finally { socket.cancel(); }
    }

    @Override public void onOpen(WebSocket socket,Response response) {
        try {
            if (google) socket.send(new JSONObject().put("setup",new JSONObject().put("model","models/" + model)
                .put("generationConfig",new JSONObject().put("responseModalities",new JSONArray().put("AUDIO")))
                .put("outputAudioTranscription",new JSONObject())).toString());
            else {
                socket.send(new JSONObject().put("type","conversation.item.create").put("item",new JSONObject()
                    .put("type","message").put("role","user").put("content",new JSONArray().put(new JSONObject()
                    .put("type","input_text").put("text",context)))).toString());
                socket.send(new JSONObject().put("type","response.create").put("response",new JSONObject()
                    .put("output_modalities",new JSONArray().put("audio")).put("max_output_tokens",1024)).toString());
            }
        } catch (Exception e) { fail(502,"Could not start the voice turn."); }
    }

    @Override public void onMessage(WebSocket socket,ByteString bytes) { onMessage(socket,bytes.utf8()); }
    @Override public void onMessage(WebSocket socket,String value) {
        if (done.getCount()==0) return;
        try {
            JSONObject event=new JSONObject(value);
            if (google) {
                if (event.has("setupComplete")) {
                    socket.send(new JSONObject().put("realtimeInput",new JSONObject().put("text",context)).toString());
                    return;
                }
                JSONObject content=event.optJSONObject("serverContent");
                if (content==null) return;
                JSONObject line=content.optJSONObject("outputTranscription");
                if (line!=null) transcript.append(line.optString("text"));
                JSONObject turn=content.optJSONObject("modelTurn");
                JSONArray parts=turn==null ? null : turn.optJSONArray("parts");
                if (parts!=null) for (int i=0;i<parts.length();i++) {
                    JSONObject chunk=parts.getJSONObject(i).optJSONObject("inlineData");
                    if (chunk!=null && chunk.optString("mimeType").startsWith("audio/pcm")) append(chunk.getString("data"));
                }
                if (content.optBoolean("turnComplete")) done.countDown();
            } else {
                switch(event.optString("type")) {
                    case "response.output_audio.delta": append(event.getString("delta")); break;
                    case "response.output_audio_transcript.delta": transcript.append(event.optString("delta")); break;
                    case "response.done": done.countDown(); break;
                    case "error": fail(502,"The realtime provider rejected the voice turn."); break;
                }
            }
        } catch (Exception e) { fail(502,"The voice model returned an unsupported audio response."); }
    }

    private void append(String chunk) throws Exception {
        byte[] bytes=Base64.decode(chunk,Base64.DEFAULT);
        if (audio.size()+bytes.length>3_000_000) throw new IllegalStateException();
        audio.write(bytes);
    }

    private String wav() {
        byte[] pcm=audio.toByteArray();
        ByteBuffer wave=ByteBuffer.allocate(44+pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        wave.putInt(0x46464952).putInt(36+pcm.length).putInt(0x45564157).putInt(0x20746d66)
            .putInt(16).putShort((short)1).putShort((short)1).putInt(24000).putInt(48000)
            .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(pcm.length).put(pcm);
        return Base64.encodeToString(wave.array(),Base64.NO_WRAP);
    }

    private synchronized void fail(int status,String message) {
        if (done.getCount()==0) return;
        failure=new DirectRouter.Failure(status,message);
        done.countDown();
    }
    @Override public void onFailure(WebSocket socket,Throwable error,Response response) {
        fail(response==null ? 502 : response.code(),"Could not connect to the selected voice model.");
    }
    @Override public void onClosing(WebSocket socket,int code,String reason) { fail(502,"The voice connection closed before the reply finished."); }
}
