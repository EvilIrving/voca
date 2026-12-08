#!/usr/bin/env node
/**
 * 将牛津 3000、朗文 3000 与 Averil Coxhead AWL 570 词族合并清洗为客户端本机索引
 * android/app/src/main/assets/lexicon.json。
 *
 * 用法：
 *   node tools/build-lexicon.mjs \
 *     --oxford ~/Documents/code/md-ideas/英语/The_Oxford_3000.txt \
 *     --longman ~/Documents/code/md-ideas/英语/longman_3000_list.txt \
 *     --awl /tmp/awl.json
 */

import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "..");
const defaultOut = path.join(repoRoot, "android/app/src/main/assets/lexicon.json");

const CEFR_RANK = { A1: 1, A2: 2, B1: 3, B2: 4 };

function parseArgs(argv) {
  const args = { out: defaultOut };
  for (let i = 0; i < argv.length; i++) {
    const k = argv[i];
    if (k === "--oxford") args.oxford = argv[++i];
    else if (k === "--longman") args.longman = argv[++i];
    else if (k === "--awl") args.awl = argv[++i];
    else if (k === "--out") args.out = argv[++i];
  }
  if (!args.oxford || !args.longman || !args.awl) {
    console.error("缺少输入参数：需要 --oxford、--longman 与 --awl");
    process.exit(2);
  }
  return args;
}

function normalizeWord(raw) {
  return raw
    .replace(/[’‘]/g, "'")
    .replace(/[‑–—]/g, "-")
    .replace(/\([^)]*\)/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .replace(/\d+$/g, "")
    .trim()
    .toLowerCase();
}

function parseOxford(filePath) {
  const rawLines = fs.readFileSync(filePath, "utf8").split(/\r?\n/);
  const joined = [];
  for (const raw of rawLines) {
    const s = raw.trim();
    if (!s || s.startsWith("The Oxford 3000")) continue;
    // PDF 拆行会把末尾缺少 CEFR 级别的条目断到下一行，先拼接再解析。
    if (joined.length > 0 && !/(?:A1|A2|B1|B2)$/.test(joined[joined.length - 1])) {
      joined[joined.length - 1] = `${joined[joined.length - 1]} ${s}`;
    } else {
      joined.push(s);
    }
  }

  const posRe =
    /\s+((?:indefinite article|definite article|modal v\.|auxiliary v\.|linking v\.|infinitive marker|ordinal number|number|adj\.|adv\.|conj\.|det\.|exclam\.|n\.|noun\.|prep\.|pron\.|v\.|predet\.)(?:\s*\/\s*(?:adj|adv|conj|det|exclam|n|noun|number|prep|pron|v)\.?)*.*)/;

  const map = new Map();
  let parsedLines = 0;
  for (const line of joined) {
    const m = posRe.exec(line);
    if (!m) {
      throw new Error(`Oxford 无法解析条目: ${line}`);
    }
    const rawHead = line.slice(0, m.index).trim();
    const rest = m[1];
    const levels = rest.match(/\b(?:A1|A2|B1|B2)\b/g);
    if (!levels || levels.length === 0) {
      throw new Error(`Oxford 缺少 CEFR 级别: ${line}`);
    }
    parsedLines++;
    const lowest = levels.reduce((best, lv) => (CEFR_RANK[lv] < CEFR_RANK[best] ? lv : best), levels[0]);
    // 处理形如 "a, an" 的并列词头。
    for (const part of rawHead.split(",")) {
      const word = normalizeWord(part);
      if (!word) continue;
      if (!/^[a-z][a-z\s\-']*$/.test(word)) {
        throw new Error(`Oxford 规范化后出现非法字符: "${rawHead}" -> "${word}"`);
      }
      const prev = map.get(word);
      if (!prev || CEFR_RANK[lowest] < CEFR_RANK[prev]) {
        map.set(word, lowest);
      }
    }
  }
  return { map, parsedLines };
}

function parseLongman(filePath) {
  const rawLines = fs.readFileSync(filePath, "utf8").split(/\r?\n/);
  const tagTailRe = /\s+([SW][123](?:,\s*[SW][123])*)$/;
  const posList =
    "(?:indefinite article|definite article|modal verb|auxiliary verb|phrasal verb|determiner|predeterminer|interjection|preposition|conjunction|pronoun|auxiliary|modal|number|prep|conj|pron|adj|adv|det|n|v)";
  const posTailRe = new RegExp(`\\s+(${posList}(?:,\\s*${posList})*)$`);

  const map = new Map();
  let parsedLines = 0;
  for (const raw of rawLines) {
    const s = raw.trim();
    if (!s) continue;
    const tm = tagTailRe.exec(s);
    if (!tm) {
      throw new Error(`Longman 缺少频段标记: ${s}`);
    }
    const tags = tm[1].match(/[SW][123]/g) || [];
    let beforeTags = s.slice(0, tm.index).trim();
    const pm = posTailRe.exec(beforeTags);
    const rawHead = pm ? beforeTags.slice(0, pm.index).trim() : beforeTags;
    const word = normalizeWord(rawHead);
    if (!word || !/^[a-z][a-z\s\-']*$/.test(word)) {
      throw new Error(`Longman 规范化后出现非法字符: "${s}" -> "${word}"`);
    }
    parsedLines++;
    const rec = map.get(word) || { spoken: 0, written: 0 };
    for (const t of tags) {
      const band = Number(t[1]);
      if (t[0] === "S") {
        rec.spoken = rec.spoken === 0 ? band : Math.min(rec.spoken, band);
      } else if (t[0] === "W") {
        rec.written = rec.written === 0 ? band : Math.min(rec.written, band);
      }
    }
    map.set(word, rec);
  }
  return { map, parsedLines };
}

function parseAwl(filePath) {
  const doc = JSON.parse(fs.readFileSync(filePath, "utf8"));
  const sublists = doc.sublists || doc;
  const map = new Map();
  let familyCount = 0;
  for (const [key, families] of Object.entries(sublists)) {
    const sublistNum = Number(String(key).replace(/^sublist_/, ""));
    if (!Number.isInteger(sublistNum) || sublistNum < 1 || sublistNum > 10) {
      throw new Error(`AWL 非法分组键: ${key}`);
    }
    for (const [rawHead, val] of Object.entries(families)) {
      const head = normalizeWord(rawHead);
      if (!head || !/^[a-z][a-z\s\-']*$/.test(head)) {
        throw new Error(`AWL 词头非法: "${rawHead}" -> "${head}"`);
      }
      const rawForms = Array.isArray(val) ? val : Array.isArray(val?.subwords) ? val.subwords : [];
      const forms = [...new Set(rawForms.map(normalizeWord).filter((f) => f && f !== head))].sort();
      familyCount++;
      map.set(head, { awl: sublistNum, forms });
    }
  }
  return { map, familyCount };
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  const ox = parseOxford(args.oxford);
  const lm = parseLongman(args.longman);
  const awl = parseAwl(args.awl);

  const allWords = new Set([...ox.map.keys(), ...lm.map.keys(), ...awl.map.keys()]);
  const sortedWords = [...allWords].sort();

  const entries = [];
  for (const w of sortedWords) {
    const item = { w };
    const c = ox.map.get(w);
    if (c) item.c = c;
    const l = lm.map.get(w);
    if (l?.spoken) item.s = l.spoken;
    if (l?.written) item.r = l.written;
    const a = awl.map.get(w);
    if (a) {
      item.a = a.awl;
      if (a.forms.length > 0) item.f = a.forms;
    }
    entries.push(item);
  }

  const outJson = JSON.stringify({ entries });
  fs.mkdirSync(path.dirname(args.out), { recursive: true });
  fs.writeFileSync(args.out, outJson, "utf8");

  const gzBytes = zlib.gzipSync(Buffer.from(outJson, "utf8")).length;
  const spokenCount = entries.filter((e) => e.s).length;
  const writtenOnlyCount = entries.filter((e) => !e.s && e.r).length;
  const cefrCount = entries.filter((e) => e.c).length;
  const awlEntries = entries.filter((e) => e.a);
  const awlFormSet = new Set();
  for (const e of awlEntries) {
    awlFormSet.add(e.w);
    for (const f of e.f || []) awlFormSet.add(f);
  }

  console.log(
    JSON.stringify(
      {
        out: path.relative(repoRoot, args.out),
        rawBytes: Buffer.byteLength(outJson, "utf8"),
        gzipBytes: gzBytes,
        totalEntries: entries.length,
        oxfordLines: ox.parsedLines,
        oxfordUniqueWords: cefrCount,
        longmanLines: lm.parsedLines,
        longmanSpokenWords: spokenCount,
        longmanWrittenOnlyWords: writtenOnlyCount,
        awlFamilies: awl.familyCount,
        awlUniqueForms: awlFormSet.size,
      },
      null,
      2,
    ),
  );
}

main();
