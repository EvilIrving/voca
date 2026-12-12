#!/usr/bin/env node
/**
 * 批量校验六家语音合成精选音色并生成静态试听 MP3（24kHz 单声道 32kbps）。
 *
 * 用法：
 *   node tools/gen-voice-previews.mjs                # 跳过已存在文件，补齐缺失
 *   node tools/gen-voice-previews.mjs --force        # 全部重新生成
 *   node tools/gen-voice-previews.mjs --only azure   # 仅生成指定一家
 */
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..");
const OUT_ROOT = path.join(ROOT, "site", "voices");
const SAMPLE_TEXT =
  "Hey! Ready to practice some natural English today? Take your time, and just say whatever comes to mind.";

const VOICES = [
  // Doubao Seed-TTS 3.0 (同时作为官方托管音色)
  { vendor: "doubao", id: "multi_female_lisa_v3_uranus_bigtts", name: "Lisa" },
  { vendor: "doubao", id: "multi_male_tim_v3_uranus_bigtts", name: "Tim" },
  { vendor: "doubao", id: "multi_female_stokie_v3_uranus_bigtts", name: "Stokie" },
  { vendor: "doubao", id: "multi_female_yingyujiaoxue_v3_uranus_bigtts", name: "Tina" },
  { vendor: "doubao", id: "multi_female_xiaohe_taiwan_v3_uranus_bigtts", name: "小何" },
  { vendor: "doubao", id: "multi_male_m191_v3_uranus_bigtts", name: "云舟" },

  // Qwen Audio 3.1 TTS Flash
  { vendor: "qwen", id: "longanhuan_v3.1", name: "龙安欢" },
  { vendor: "qwen", id: "longanlingxin_v3.1", name: "龙安灵心" },
  { vendor: "qwen", id: "xunanchuan_v3.1", name: "许南川" },
  { vendor: "qwen", id: "longanfengyue_v3.1", name: "龙安风悦" },
  { vendor: "qwen", id: "andi_v3.1", name: "安迪" },

  // Tencent 超自然大模型 2.0
  { vendor: "tencent", id: "402000", name: "云晓芙" },
  { vendor: "tencent", id: "402001", name: "云小团" },
  { vendor: "tencent", id: "402002", name: "云大围" },
  { vendor: "tencent", id: "403006", name: "YunMia" },
  { vendor: "tencent", id: "403007", name: "YunLeo" },

  // Gemini 3.8 Flash TTS
  { vendor: "gemini", id: "Aoede", name: "Aoede" },
  { vendor: "gemini", id: "Zephyr", name: "Zephyr" },
  { vendor: "gemini", id: "Kore", name: "Kore" },
  { vendor: "gemini", id: "Charon", name: "Charon" },
  { vendor: "gemini", id: "Puck", name: "Puck" },

  // OpenAI Realtime 2.1 Mini
  { vendor: "openai", id: "marin", name: "marin" },
  { vendor: "openai", id: "cedar", name: "cedar" },
  { vendor: "openai", id: "coral", name: "coral" },
  { vendor: "openai", id: "sage", name: "sage" },
  { vendor: "openai", id: "ash", name: "ash" },

  // Azure DragonHD / DragonHDOmni
  { vendor: "azure", id: "en-US-Ava:DragonHDLatestNeural", name: "Ava" },
  { vendor: "azure", id: "en-US-Andrew:DragonHDLatestNeural", name: "Andrew" },
  { vendor: "azure", id: "en-US-Emma:DragonHDLatestNeural", name: "Emma" },
  { vendor: "azure", id: "en-US-Brian:DragonHDLatestNeural", name: "Brian" },
  { vendor: "azure", id: "en-GB-Sonia:DragonHDLatestNeural", name: "Sonia" },
  { vendor: "azure", id: "en-GB-Ryan:DragonHDLatestNeural", name: "Ryan" },
];

function loadEnv(filePath) {
  const env = { ...process.env };
  if (!fs.existsSync(filePath)) return env;
  for (const rawLine of fs.readFileSync(filePath, "utf8").split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf("=");
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let val = line.slice(eq + 1).trim();
    if ((val.startsWith('"') && val.endsWith('"')) || (val.startsWith("'") && val.endsWith("'"))) {
      val = val.slice(1, -1);
    }
    if (!env[key]) env[key] = val;
  }
  return env;
}

function safeFileId(id) {
  return id.replace(/:/g, "_");
}

function stripWavHeader(buf) {
  if (buf.length < 44) return buf;
  if (buf.toString("ascii", 0, 4) !== "RIFF" || buf.toString("ascii", 8, 12) !== "WAVE") {
    return buf;
  }
  let offset = 12;
  while (offset + 8 <= buf.length) {
    const chunkId = buf.toString("ascii", offset, offset + 4);
    const chunkSize = buf.readUInt32LE(offset + 4);
    if (chunkId === "data") {
      return buf.subarray(offset + 8, Math.min(buf.length, offset + 8 + chunkSize));
    }
    offset += 8 + chunkSize + (chunkSize % 2);
  }
  return buf.subarray(44);
}

function pcm24kToMp3(pcmBuf, outPath) {
  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  const res = spawnSync(
    "ffmpeg",
    [
      "-y",
      "-hide_banner",
      "-loglevel",
      "error",
      "-f",
      "s16le",
      "-ar",
      "24000",
      "-ac",
      "1",
      "-i",
      "pipe:0",
      "-codec:a",
      "libmp3lame",
      "-b:a",
      "32k",
      "-ar",
      "24000",
      "-ac",
      "1",
      outPath,
    ],
    { input: pcmBuf }
  );
  if (res.status !== 0) {
    throw new Error(`ffmpeg failed: ${res.stderr?.toString() || res.status}`);
  }
}

function probeDurationSec(filePath) {
  const res = spawnSync(
    "ffprobe",
    ["-v", "error", "-show_entries", "format=duration", "-of", "default=nk=1:nw=1", filePath],
    { encoding: "utf8" }
  );
  const sec = Number.parseFloat((res.stdout || "").trim());
  return Number.isFinite(sec) ? sec : 0;
}

async function synthDoubao(voice, text, env) {
  const apiKey = env.DOUBAO_API_KEY;
  if (!apiKey) throw new Error("missing DOUBAO_API_KEY");
  const url = `https://voice.cn-beijing.volces.com/api/v3/text-to-speech/${encodeURIComponent(voice)}/streaming`;
  const resp = await fetch(url, {
    method: "POST",
    headers: {
      "X-Api-Key": apiKey,
      "X-Request-Id": crypto.randomUUID(),
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      text,
      model_id: "doubao-seed-tts-3.0",
      output_format: { format: "pcm", sample_rate: 24000 },
    }),
  });
  const body = await resp.text();
  if (!resp.ok) throw new Error(`doubao http ${resp.status}: ${body.slice(0, 200)}`);
  const chunks = [];
  for (const line of body.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed) continue;
    const ev = JSON.parse(trimmed);
    if (ev.event === "audio" && ev.audio) {
      chunks.push(Buffer.from(ev.audio, "base64"));
    } else if (ev.event === "error") {
      throw new Error(`doubao err ${ev.error?.code}: ${ev.error?.message}`);
    }
  }
  return Buffer.concat(chunks);
}

async function synthQwen(voice, text, env) {
  const apiKey = env.DASHSCOPE_API_KEY;
  if (!apiKey) throw new Error("missing DASHSCOPE_API_KEY");
  const taskId = crypto.randomUUID().replace(/-/g, "");
  return new Promise((resolve, reject) => {
    const chunks = [];
    let settled = false;
    const done = (err, buf) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { ws.close(); } catch {}
      if (err) reject(err);
      else resolve(buf);
    };
    const timer = setTimeout(() => done(new Error("qwen timeout")), 25000);
    const ws = new WebSocket("wss://dashscope.aliyuncs.com/api-ws/v1/inference", {
      headers: { Authorization: `Bearer ${apiKey}` },
    });
    ws.binaryType = "arraybuffer";
    ws.addEventListener("open", () => {
      ws.send(
        JSON.stringify({
          header: { action: "run-task", task_id: taskId, streaming: "duplex" },
          payload: {
            task_group: "audio",
            task: "tts",
            function: "SpeechSynthesizer",
            model: "qwen-audio-3.1-tts-flash",
            parameters: {
              text_type: "PlainText",
              voice,
              format: "pcm",
              sample_rate: 24000,
            },
            input: {},
          },
        })
      );
    });
    ws.addEventListener("message", (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        chunks.push(Buffer.from(ev.data));
        return;
      }
      const msg = JSON.parse(String(ev.data));
      const event = msg?.header?.event;
      if (event === "task-started") {
        ws.send(
          JSON.stringify({
            header: { action: "continue-task", task_id: taskId, streaming: "duplex" },
            payload: { input: { text } },
          })
        );
        ws.send(
          JSON.stringify({
            header: { action: "finish-task", task_id: taskId, streaming: "duplex" },
            payload: { input: {} },
          })
        );
      } else if (event === "task-finished") {
        done(null, Buffer.concat(chunks));
      } else if (event === "task-failed") {
        done(new Error(`qwen ${msg.header.error_code}: ${msg.header.error_message}`));
      }
    });
    ws.addEventListener("error", (e) => done(new Error(`qwen ws error: ${e.message || e}`)));
    ws.addEventListener("close", (e) => {
      if (!settled) done(new Error(`qwen closed ${e.code}: ${e.reason}`));
    });
  });
}

async function synthTencent(voiceType, text, env) {
  const appId = env.TECENT_APPID;
  const secretId = env.TECENT_SECRETID;
  const secretKey = env.TECENT_SECRETKEY;
  if (!appId || !secretId || !secretKey) throw new Error("missing TECENT_*");
  const now = Math.floor(Date.now() / 1000);
  const sessionId = crypto.randomUUID();
  const params = {
    Action: "TextToStreamAudioWSv2",
    AppId: appId,
    Codec: "pcm",
    Expired: String(now + 3600),
    SampleRate: "24000",
    SecretId: secretId,
    SessionId: sessionId,
    Timestamp: String(now),
    VoiceType: voiceType,
  };
  const sortedQuery = Object.keys(params)
    .sort()
    .map((k) => `${k}=${params[k]}`)
    .join("&");
  const signOrigin = `GETtts.cloud.tencent.com/stream_wsv2?${sortedQuery}`;
  const signature = crypto.createHmac("sha1", secretKey).update(signOrigin).digest("base64");
  const url = `wss://tts.cloud.tencent.com/stream_wsv2?${sortedQuery}&Signature=${encodeURIComponent(signature)}`;

  return new Promise((resolve, reject) => {
    const chunks = [];
    let settled = false;
    const done = (err, buf) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { ws.close(); } catch {}
      if (err) reject(err);
      else resolve(buf);
    };
    const timer = setTimeout(() => done(new Error("tencent timeout")), 25000);
    const ws = new WebSocket(url);
    ws.binaryType = "arraybuffer";
    ws.addEventListener("message", (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        chunks.push(Buffer.from(ev.data));
        return;
      }
      const msg = JSON.parse(String(ev.data));
      if (msg.code && msg.code !== 0) {
        done(new Error(`tencent ${msg.code}: ${msg.message}`));
        return;
      }
      if (msg.ready === 1) {
        ws.send(JSON.stringify({ session_id: sessionId, message_id: crypto.randomUUID(), action: "ACTION_SYNTHESIS", data: text }));
        ws.send(JSON.stringify({ session_id: sessionId, message_id: crypto.randomUUID(), action: "ACTION_COMPLETE", data: "" }));
      }
      if (msg.final === 1) {
        done(null, Buffer.concat(chunks));
      }
    });
    ws.addEventListener("error", (e) => done(new Error(`tencent ws error: ${e.message || e}`)));
    ws.addEventListener("close", (e) => {
      if (!settled) done(new Error(`tencent closed ${e.code}: ${e.reason}`));
    });
  });
}

async function synthGemini(voice, text, env) {
  const apiKey = env.GEMINI_API_KEY;
  if (!apiKey) throw new Error("missing GEMINI_API_KEY");
  const url = `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash-tts:generateContent?key=${encodeURIComponent(apiKey)}`;
  const resp = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      contents: [{ parts: [{ text }] }],
      generationConfig: {
        responseModalities: ["AUDIO"],
        speechConfig: {
          voiceConfig: { prebuiltVoiceConfig: { voiceName: voice } },
        },
      },
    }),
  });
  const body = await resp.text();
  if (!resp.ok) throw new Error(`gemini http ${resp.status}: ${body.slice(0, 200)}`);
  const parsed = JSON.parse(body);
  const parts = parsed?.candidates?.[0]?.content?.parts || [];
  for (const part of parts) {
    if (part?.inlineData?.data) {
      return stripWavHeader(Buffer.from(part.inlineData.data, "base64"));
    }
  }
  throw new Error("gemini returned no audio");
}

async function synthOpenAi(voice, text, env) {
  const apiKey = env.OPENAI_API_KEY;
  if (!apiKey) throw new Error("missing OPENAI_API_KEY");
  const model = "gpt-realtime-2.1-mini";
  return new Promise((resolve, reject) => {
    const chunks = [];
    let settled = false;
    const done = (err, buf) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { ws.close(); } catch {}
      if (err) reject(err);
      else resolve(buf);
    };
    const timer = setTimeout(() => done(new Error("openai timeout")), 25000);
    const ws = new WebSocket(`wss://api.openai.com/v1/realtime?model=${model}`, {
      headers: { Authorization: `Bearer ${apiKey}` },
    });
    ws.addEventListener("open", () => {
      ws.send(
        JSON.stringify({
          type: "session.update",
          session: {
            type: "realtime",
            model,
            output_modalities: ["audio"],
            instructions:
              "You are a text-to-speech narrator. Read the exact user text verbatim in a natural spoken voice. Do not add, omit, or reply.",
            audio: {
              output: {
                format: { type: "audio/pcm", rate: 24000 },
                voice,
              },
            },
          },
        })
      );
      ws.send(
        JSON.stringify({
          type: "conversation.item.create",
          item: {
            type: "message",
            role: "user",
            content: [{ type: "input_text", text }],
          },
        })
      );
      ws.send(
        JSON.stringify({
          type: "response.create",
          response: { output_modalities: ["audio"] },
        })
      );
    });
    ws.addEventListener("message", (ev) => {
      const msg = JSON.parse(String(ev.data));
      if ((msg.type === "response.output_audio.delta" || msg.type === "response.audio.delta") && msg.delta) {
        chunks.push(Buffer.from(msg.delta, "base64"));
      } else if (msg.type === "response.done") {
        if (msg.response?.status === "failed") {
          const e = msg.response?.status_details?.error;
          done(new Error(`openai ${e?.code}: ${e?.message}`));
        } else {
          done(null, Buffer.concat(chunks));
        }
      } else if (msg.type === "error") {
        done(new Error(`openai ${msg.error?.code}: ${msg.error?.message}`));
      }
    });
    ws.addEventListener("error", (e) => done(new Error(`openai ws error: ${e.message || e}`)));
    ws.addEventListener("close", (e) => {
      if (!settled) done(new Error(`openai closed ${e.code}: ${e.reason}`));
    });
  });
}

async function synthAzure(voice, text, env) {
  const key = env.AZURE_SPEECH_KEY;
  const region = env.AZURE_SPEECH_REGION;
  if (!key || !region) throw new Error("missing AZURE_SPEECH_KEY or AZURE_SPEECH_REGION");
  const lang = voice.startsWith("en-GB-") ? "en-GB" : "en-US";
  const ssml = `<speak version="1.0" xml:lang="${lang}"><voice name="${voice}">${text}</voice></speak>`;
  const resp = await fetch(`https://${region}.tts.speech.microsoft.com/cognitiveservices/v1`, {
    method: "POST",
    headers: {
      "Ocp-Apim-Subscription-Key": key,
      "Content-Type": "application/ssml+xml",
      "X-Microsoft-OutputFormat": "riff-24khz-16bit-mono-pcm",
      "User-Agent": "VocaVoicePreviewGen",
    },
    body: ssml,
  });
  if (!resp.ok) {
    const errText = await resp.text();
    throw new Error(`azure http ${resp.status}: ${errText.slice(0, 200)}`);
  }
  return stripWavHeader(Buffer.from(await resp.arrayBuffer()));
}

const SYNTH = {
  doubao: synthDoubao,
  qwen: synthQwen,
  tencent: synthTencent,
  gemini: synthGemini,
  openai: synthOpenAi,
  azure: synthAzure,
};

async function main() {
  const args = process.argv.slice(2);
  const force = args.includes("--force");
  const onlyIdx = args.indexOf("--only");
  const onlyVendor = onlyIdx >= 0 ? args[onlyIdx + 1] : null;
  const env = loadEnv(path.join(ROOT, ".env"));

  const targets = onlyVendor ? VOICES.filter((v) => v.vendor === onlyVendor) : VOICES;
  let okCount = 0;
  let failCount = 0;
  for (const item of targets) {
    const outPath = path.join(OUT_ROOT, item.vendor, `${safeFileId(item.id)}.mp3`);
    if (!force && fs.existsSync(outPath) && fs.statSync(outPath).size > 4000) {
      const dur = probeDurationSec(outPath);
      console.log(`SKIP  ${item.vendor}/${item.id} (${dur.toFixed(1)}s, ${(fs.statSync(outPath).size / 1024).toFixed(1)} KB)`);
      okCount++;
      continue;
    }
    try {
      const pcm = await SYNTH[item.vendor](item.id, SAMPLE_TEXT, env);
      if (!pcm || pcm.length < 4800) {
        throw new Error(`pcm too short (${pcm?.length || 0} bytes)`);
      }
      pcm24kToMp3(pcm, outPath);
      const sizeKb = (fs.statSync(outPath).size / 1024).toFixed(1);
      const dur = probeDurationSec(outPath);
      console.log(`OK    ${item.vendor}/${item.id} (${dur.toFixed(1)}s, ${sizeKb} KB)`);
      okCount++;
    } catch (err) {
      console.error(`FAIL  ${item.vendor}/${item.id} -> ${err.message}`);
      failCount++;
    }
  }
  console.log(`\nSummary: ${okCount} ok, ${failCount} failed`);
  if (failCount > 0) process.exit(1);
}

main();
