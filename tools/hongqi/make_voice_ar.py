#!/usr/bin/env python3
"""Record the Arabic guidance clips for ClipVoice (core/voice/ClipVoice.kt).

Every fixed piece that ArNavStrings (core/i18n/NavStrings.kt) puts in a spoken line becomes one
clip: 16 kHz mono 16-bit PCM, silence trimmed, in <out>/NNNN.pcm, listed in <out>/index.tsv as
"file<TAB>text". Keep the phrase list in step with ArNavStrings.

Voice, by VOICE_ENGINE:
  chatterbox  Resemble AI's Chatterbox Multilingual (MIT, open source), run here on the CPU.
              Optional CHATTERBOX_REF: a short WAV whose voice it takes.
  elevenlabs  ElevenLabs (ELEVENLABS_API_KEY, voice ELEVENLABS_VOICE).
  google      Google Cloud Text-to-Speech (GOOGLE_TTS_KEY, voice GOOGLE_TTS_VOICE).
  edge        Microsoft Edge read-aloud (EDGE_VOICE), the default.
Unset: google when GOOGLE_TTS_KEY is set, else edge. Needs ffmpeg.

usage: make_voice_ar.py <out dir>
"""
import asyncio
import base64
import json
import os
import subprocess
import sys
import tempfile
import urllib.request

OUT = sys.argv[1]
PUNCT = set("،,.؛:!?؟")


def tokenize(text):
    out = []
    for raw in text.split():
        w, tail = raw, []
        while w and w[0] in PUNCT:
            out.append(w[0]); w = w[1:]
        while w and w[-1] in PUNCT:
            tail.insert(0, w[-1]); w = w[:-1]
        if w:
            out.append(w)
        out += tail
    return out


def phrases():
    p = []
    sides = ["يساراً", "قليلاً إلى اليسار", "بحدة إلى اليسار", "يميناً", "قليلاً إلى اليمين",
             "بحدة إلى اليمين", "إلى الأمام"]
    for d in sides:
        p += ["انعطف " + d, "اتجه " + d]
    p += ["تابع", "تابع المسير", "انطلق", "اندمج", "وصلت", "ابدأ المسار", "وصلت إلى وجهتك",
          "اندمج في الطريق", "ادخل المنحدر", "اسلك المخرج", "رقم", "باتجاه",
          "إلى", "على", "في", "نحو",
          "عند التفرع", "الزم اليسار", "الزم اليمين", "اتجه نحو",
          "ادخل الدوّار", "واسلك المخرج الأول", "واسلك المخرج الثاني", "واسلك المخرج الثالث",
          "واسلك المخرج الرابع", "واسلك المخرج الخامس", "واسلك المخرج رقم",
          "اخرج من الدوّار", "استدر للخلف", "اعبر بالعبّارة",
          "توجه إلى بداية المسار", "ارجع إلى المسار", "بدأ المسار", "خرجت عن المسار",
          "أنت تتبع المسار", "وجهتك على اليسار", "وجهتك على اليمين",
          "ستكون وجهتك على اليسار", "ستكون وجهتك على اليمين", "وجهتك أمامك",
          "بدأ التوجيه", "وصلت إلى التوقف", "التوقف", "سيكون على اليسار",
          "سيكون على اليمين", "أمامك", "ثم", "انعطف يساراً إلى الموقف", "انعطف يميناً إلى الموقف",
          "تم اختيار طريق أسرع", "يوجد طريق أسرع يوفّر حوالي", "دقيقة",
          "جارٍ إعادة حساب المسار", "تعذّر إضافة التوقفات إلى هذا المسار", "سأحاول مرة أخرى",
          "سنتبع طريقاً أسرع", "التوجيه الصوتي يعمل", "بعد أربعمئة متر",
          "تجاوز الإشارة الضوئية", "عند الإشارة", "عند إشارة التوقف", "عند إشارة التوقف التالية",
          "بعد"]
    for side in ("اليسرى", "اليمنى", "الوسطى"):
        p += ["استخدم المسارب " + side, "استخدم المسرب " + side]
    for n in range(2, 11):
        p.append("تجاوز %d إشارات ضوئية" % n)
    # spokenDistance, metric
    for m in range(10, 950, 10):
        p.append("%d متر" % m)
    p += ["كيلو متر", "كيلو مترين"]
    compact = os.environ.get("VOICE_SET", "").strip() == "compact"
    if compact:
        # Compact: kilometers are spoken from number clips (ClipVoice joins "12.3" as 12, فاصلة, 3).
        p += ["فاصلة", "صفر"]
        for n in range(1, 201):
            p.append(str(n))
        out, keys = [], set()
        for x in p:
            k = " ".join(tokenize(x))
            if k not in keys:
                keys.add(k); out.append(x)
        return out
    seen = set()
    for t in range(11, 301):  # 1.1 .. 30.0 km in tenths
        if t == 20:  # 2 km is "كيلو مترين"
            continue
        s = ("%.1f" % (t / 10)).rstrip("0").rstrip(".")
        if s not in seen:
            seen.add(s); p.append(s + " كيلو متر")
    for k in range(31, 201):
        p.append("%d كيلو متر" % k)
    for n in range(1, 121):
        p.append(str(n))
    out, keys = [], set()
    for x in p:
        k = " ".join(tokenize(x))
        if k not in keys:
            keys.add(k); out.append(x)
    return out


FULL = ("equalizer=f=140:t=q:w=1.0:g=5,equalizer=f=3000:t=q:w=1.2:g=3,"
        "acompressor=threshold=-20dB:ratio=4:attack=5:release=120:makeup=4,")


def to_pcm(src, dst, raw_rate=None):
    pre = ["-f", "s16le", "-ar", str(raw_rate), "-ac", "1"] if raw_rate else []
    fx = FULL if os.environ.get("VOICE_FX", "").strip() == "full" else ""
    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-y", *pre, "-i", src,
        "-af", fx + "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.02,"
               "areverse,silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.04,areverse,"
               "volume=0dB,alimiter=limit=0.95",
        "-ac", "1", "-ar", "16000", "-f", "s16le", dst], check=True)


def google(text, dst, key, voice):
    body = json.dumps({
        "input": {"text": text},
        "voice": {"languageCode": voice[:5], "name": voice},
        "audioConfig": {"audioEncoding": "LINEAR16", "sampleRateHertz": 16000, "speakingRate": 0.97},
    }).encode()
    url = "https://texttospeech.googleapis.com/v1/text:synthesize"
    req = urllib.request.Request(url, body, {"Content-Type": "application/json", "X-Goog-Api-Key": key})
    with urllib.request.urlopen(req, timeout=60) as r:
        audio = base64.b64decode(json.load(r)["audioContent"])
    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as f:
        f.write(audio); tmp = f.name
    to_pcm(tmp, dst); os.unlink(tmp)


def elevenlabs(text, dst, key, voice):
    body = json.dumps({"text": text, "model_id": "eleven_multilingual_v2",
                       "voice_settings": {"stability": 0.75, "similarity_boost": 0.85, "style": 0.0,
                                          "use_speaker_boost": True}}).encode()
    url = "https://api.elevenlabs.io/v1/text-to-speech/%s?output_format=pcm_16000" % voice
    req = urllib.request.Request(url, body, {"Content-Type": "application/json", "xi-api-key": key})
    with urllib.request.urlopen(req, timeout=120) as r:
        audio = r.read()
    with tempfile.NamedTemporaryFile(suffix=".raw", delete=False) as f:
        f.write(audio); tmp = f.name
    to_pcm(tmp, dst, raw_rate=16000); os.unlink(tmp)


def chatterbox_all(items):
    import torch
    import torchaudio
    from chatterbox.mtl_tts import ChatterboxMultilingualTTS
    torch.set_num_threads(os.cpu_count() or 4)
    model = ChatterboxMultilingualTTS.from_pretrained(device="cpu")
    ref = os.environ.get("CHATTERBOX_REF", "").strip() or None
    for n, (t, d) in enumerate(items):
        for attempt in range(3):
            try:
                wav = model.generate(t, language_id="ar", audio_prompt_path=ref if n == 0 else None,
                                     exaggeration=0.4, cfg_weight=0.5)
                tmp = d + ".wav"
                torchaudio.save(tmp, wav, model.sr)
                to_pcm(tmp, d); os.unlink(tmp)
                break
            except Exception:  # noqa: BLE001
                if attempt == 2:
                    raise
        if n % 25 == 0:
            print("chatterbox %d/%d" % (n, len(items)), flush=True)


async def edge_all(items, voice):
    import edge_tts
    sem = asyncio.Semaphore(6)

    async def one(text, dst):
        async with sem:
            for attempt in range(5):
                try:
                    with tempfile.NamedTemporaryFile(suffix=".mp3", delete=False) as f:
                        tmp = f.name
                    await edge_tts.Communicate(text, voice, rate="-3%").save(tmp)
                    to_pcm(tmp, dst); os.unlink(tmp)
                    return
                except Exception as e:  # noqa: BLE001
                    if attempt == 4:
                        raise
                    await asyncio.sleep(2 + attempt * 2)
    await asyncio.gather(*(one(t, d) for t, d in items))


def main():
    os.makedirs(OUT, exist_ok=True)
    items = [(t, os.path.join(OUT, "%04d.pcm" % i)) for i, t in enumerate(phrases())]
    key = os.environ.get("GOOGLE_TTS_KEY", "").strip()
    engine = os.environ.get("VOICE_ENGINE", "").strip().lower() or ("google" if key else "edge")
    used = None
    if engine == "chatterbox":
        chatterbox_all(items)
        used = "chatterbox multilingual"
    elif engine == "elevenlabs":
        ekey = os.environ["ELEVENLABS_API_KEY"].strip()
        voice = os.environ.get("ELEVENLABS_VOICE", "").strip() or "21m00Tcm4TlvDq8ikWAM"
        for t, d in items:
            elevenlabs(t, d, ekey, voice)
        used = "elevenlabs " + voice
    elif engine == "google" and key:
        voice = os.environ.get("GOOGLE_TTS_VOICE", "").strip() or "ar-XA-Wavenet-D"
        try:
            for t, d in items:
                google(t, d, key, voice)
            used = "google " + voice
        except Exception as e:  # noqa: BLE001
            print("::warning::Google voice failed (%s), using Edge" % type(e).__name__)
    if not used:
        voice = os.environ.get("EDGE_VOICE", "").strip() or "ar-JO-SanaNeural"
        asyncio.run(edge_all(items, voice))
        used = "edge " + voice
    with open(os.path.join(OUT, "index.tsv"), "w", encoding="utf-8") as f:
        for t, d in items:
            f.write("%s\t%s\n" % (os.path.basename(d), t))
    total = sum(os.path.getsize(d) for _, d in items)
    with open(os.path.join(OUT, "voice.txt"), "w") as f:
        f.write(used + "\n")
    print("voice_ar: %d clips, %.1f MB, %s" % (len(items), total / 1e6, used))


main()
