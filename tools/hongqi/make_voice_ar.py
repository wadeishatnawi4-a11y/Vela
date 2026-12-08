#!/usr/bin/env python3
"""Record the Arabic guidance clips for ClipVoice (core/voice/ClipVoice.kt).

Every fixed piece that ArNavStrings (core/i18n/NavStrings.kt) puts in a spoken line becomes one
clip: 16 kHz mono 16-bit PCM, silence trimmed, in <out>/NNNN.pcm, listed in <out>/index.tsv as
"file<TAB>text". Keep the phrase list in step with ArNavStrings.

Voice: Google Cloud Text-to-Speech when GOOGLE_TTS_KEY is set (voice GOOGLE_TTS_VOICE), else
Microsoft Edge read-aloud (voice EDGE_VOICE, needs the edge-tts package). Needs ffmpeg.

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


def to_pcm(src, dst):
    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-y", "-i", src,
        "-af", "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.02,"
               "areverse,silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.04,areverse",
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
    used = None
    if key:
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
    print("voice_ar: %d clips, %.1f MB, %s" % (len(items), total / 1e6, used))


main()
