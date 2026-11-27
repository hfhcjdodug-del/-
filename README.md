<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>روليت دبو</title>
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link href="https://fonts.googleapis.com/css2?family=Cairo:wght@700;800;900&display=swap" rel="stylesheet">
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body { height: 100%; }
  body {
    font-family: 'Cairo', sans-serif;
    color: #fff;
    background: radial-gradient(circle at top center, #592306 0%, #2b1003 55%, #120601 100%);
    min-height: 100vh;
    display: flex; flex-direction: column; justify-content: space-between;
    overflow-x: hidden;
    user-select: none; -webkit-user-select: none;
    -webkit-tap-highlight-color: transparent;
  }
  button { font-family: inherit; border: 0; cursor: pointer; }
  button:disabled { cursor: not-allowed; opacity: .75; }

  /* أشعة الخلفية — طبقة GPU واحدة وتتوقف أثناء الدوران */
  .rays {
    position: fixed; top: 50%; left: 50%;
    width: 220vmax; height: 220vmax; margin: -110vmax 0 0 -110vmax;
    background: repeating-conic-gradient(rgba(255,136,0,.06) 0deg 15deg, transparent 15deg 30deg);
    animation: spinRays 90s linear infinite;
    will-change: transform; pointer-events: none; z-index: 0;
  }
  body.spinning .rays { animation-play-state: paused; }
  @keyframes spinRays { to { transform: rotate(360deg); } }

  header, main, footer { position: relative; z-index: 1; width: 100%; max-width: 900px; margin: 0 auto; padding: 0 16px; }
  header { padding-top: 16px; display: flex; flex-direction: column; align-items: center; }
  .top-bar { width: 100%; display: flex; justify-content: flex-end; margin-bottom: 8px; }
  .sound-btn {
    display: inline-flex; align-items: center; gap: 8px;
    background: rgba(67,20,7,.9); border: 1px solid rgba(251,191,36,.5);
    color: #fef3c7; padding: 8px 16px; border-radius: 16px; font-size: 13px; font-weight: 800;
  }
  .title-pill {
    display: inline-flex; align-items: center; gap: 10px;
    background: linear-gradient(90deg, #ea580c, #f59e0b, #ea580c);
    padding: 12px 26px; border-radius: 999px; border: 2px solid #fef08a;
    box-shadow: 0 10px 30px rgba(255,107,0,.55);
  }
  .title-pill svg { width: 28px; height: 28px; color: #fef9c3; flex-shrink: 0; }
  h1 { font-size: 26px; font-weight: 900; white-space: nowrap; text-shadow: 0 2px 4px rgba(0,0,0,.45); }
  .subtitle { margin-top: 10px; text-align: center; color: #ffedd5; font-size: 14px; font-weight: 700; }

  main { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; padding-top: 18px; padding-bottom: 12px; }

  .wheel-wrap { position: relative; width: min(88vw, 340px); height: min(88vw, 340px); }
  .pointer { position: absolute; top: -22px; left: 50%; transform: translateX(-50%); z-index: 30; filter: drop-shadow(0 6px 8px rgba(0,0,0,.8)); }
  .pointer-arm { width: 44px; height: 56px; display: block; transform-origin: 50% 16%; transition: transform .06s ease-out; }
  .pointer-arm.tick-kick { transform: rotate(-28deg); }

  .bezel {
    position: relative; width: 100%; height: 100%; border-radius: 50%; padding: 14px;
    background: conic-gradient(#ff6b00, #ffd700, #ff8f00, #ffca28, #ff6b00, #ffd700, #ff6b00);
    box-shadow: 0 18px 40px rgba(0,0,0,.75), 0 0 30px rgba(255,119,0,.5);
  }
  .bulbs { position: absolute; inset: 0; pointer-events: none; }
  .rim-bulb {
    position: absolute; width: 10px; height: 10px; margin: -5px 0 0 -5px; border-radius: 50%;
    background: #5b2204;
  }
  .bulbs:not(.alt) .rim-bulb:nth-child(odd),
  .bulbs.alt .rim-bulb:nth-child(even) {
    background: radial-gradient(circle at 35% 35%, #fff 0%, #fff59d 45%, #ff9800 100%);
    box-shadow: 0 0 8px #ffd700;
  }
  .inner { position: relative; width: 100%; height: 100%; border-radius: 50%; background: #0c0a09; padding: 4px; overflow: hidden; }
  #rouletteCanvas {
    width: 100%; height: 100%; display: block; border-radius: 50%;
    will-change: transform; transform: translateZ(0); cursor: pointer;
  }
  .hub {
    position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%);
    width: 64px; height: 64px; border-radius: 50%; z-index: 20; color: #fff;
    display: flex; flex-direction: column; align-items: center; justify-content: center;
    background: radial-gradient(circle at 32% 25%, #ffcc80 0%, #ff6d00 58%, #bf360c 100%);
    box-shadow: 0 8px 18px rgba(0,0,0,.7), inset 0 3px 8px rgba(255,255,255,.7), 0 0 0 4px #ffd700;
    transition: transform .15s ease;
  }
  .hub:active:not(:disabled) { transform: translate(-50%, -50%) scale(.94); }
  .hub b { font-size: 14px; font-weight: 900; line-height: 1.1; }
  .hub small { font-size: 10px; font-weight: 800; color: #fef9c3; line-height: 1.1; }
  .stand {
    position: absolute; bottom: -16px; left: 50%; transform: translateX(-50%); z-index: -1;
    width: 176px; height: 28px; border-radius: 6px 6px 24px 24px;
    background: linear-gradient(to top, #431407, #c2410c, #f59e0b);
    border: 2px solid rgba(253,224,71,.75); border-top: 0;
  }

  .spin-btn {
    margin-top: 34px; width: 100%; max-width: 340px; padding: 14px 24px; border-radius: 16px;
    background: linear-gradient(90deg, #ea580c, #f59e0b, #ea580c);
    color: #fff; font-weight: 900; font-size: 18px; border: 2px solid #fef08a;
    box-shadow: 0 8px 24px rgba(255,107,0,.55);
    display: flex; align-items: center; justify-content: center; gap: 10px;
  }
  .spin-btn:active:not(:disabled) { transform: translateY(2px); }

  footer { text-align: center; padding: 12px 16px; font-size: 12px; color: rgba(254,215,170,.7); }

  .modal { position: fixed; inset: 0; z-index: 40; display: none; align-items: center; justify-content: center; padding: 16px; background: rgba(0,0,0,.82); }
  .modal.open { display: flex; }
  .card {
    width: 100%; max-width: 400px; text-align: center; padding: 24px; border-radius: 24px;
    background: linear-gradient(to bottom, #ea580c, #9a3412, #0c0a09);
    border: 4px solid #fcd34d; box-shadow: 0 0 50px rgba(255,167,38,.7);
    transform: scale(.94); transition: transform .2s ease;
  }
  .modal.open .card.show { transform: scale(1); }
  .badge { display: inline-block; background: linear-gradient(90deg, #fde047, #fbbf24, #fde047); color: #0c0a09; font-weight: 900; padding: 4px 20px; border-radius: 999px; font-size: 13px; border: 1px solid #fff; margin-bottom: 16px; }
  .icon-ring { margin: 0 auto 12px; width: 120px; height: 120px; border-radius: 50%; padding: 4px; background: linear-gradient(45deg, #fbbf24, #f97316, #fef08a); box-shadow: 0 0 24px rgba(255,215,0,.65); }
  .icon-ring > div { width: 100%; height: 100%; border-radius: 50%; background: #0c0a09; overflow: hidden; display: flex; align-items: center; justify-content: center; }
  #modalIconCanvas { width: 104px; height: 104px; }
  #modalSubtitleText { color: rgba(255,237,213,.9); font-size: 14px; font-weight: 700; }
  #modalTitleText { font-size: 32px; font-weight: 900; color: #fde047; margin: 4px 0 8px; text-shadow: 0 2px 8px rgba(0,0,0,.7); }
  #modalNoteText { color: rgba(254,215,170,.85); font-size: 13px; margin-bottom: 22px; }
  .again-btn { width: 100%; padding: 14px 24px; border-radius: 16px; background: linear-gradient(90deg, #fde047, #fbbf24, #facc15); color: #0c0a09; font-weight: 900; font-size: 17px; }

  #confettiCanvas { position: fixed; inset: 0; width: 100%; height: 100%; pointer-events: none; z-index: 50; }

  @media (min-width: 640px) {
    .wheel-wrap { width: 400px; height: 400px; }
    .hub { width: 96px; height: 96px; }
    .hub b { font-size: 20px; } .hub small { font-size: 13px; }
    .pointer-arm { width: 52px; height: 64px; }
    .pointer { top: -26px; }
    h1 { font-size: 36px; }
    .stand { width: 224px; }
  }
  @media (min-width: 768px) { .wheel-wrap { width: 450px; height: 450px; } }
  @media (prefers-reduced-motion: reduce) { .rays { animation: none; } }
</style>
</head>
<body>
  <div class="rays" aria-hidden="true"></div>
  <canvas id="confettiCanvas"></canvas>

  <header>
    <div class="top-bar">
      <button id="soundBtn" class="sound-btn" type="button" aria-pressed="true">
        <span id="soundIcon">🔊</span><span id="soundLabel">الصوت مفعل</span>
      </button>
    </div>
    <div class="title-pill">
      <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M4 17L2 6L8.5 11.5L12 4.5L15.5 11.5L22 6L20 17H4ZM20 19.5C20 20.05 19.55 20.5 19 20.5H5C4.45 20.5 4 20.05 4 19.5V18.5H20V19.5Z"/></svg>
      <h1>روليت دبو ★</h1>
    </div>
    <p class="subtitle">أدر العجلة واكتشف هديتك من دبو!</p>
  </header>

  <main>
    <div class="wheel-wrap">
      <div class="pointer">
        <svg id="pointerElement" class="pointer-arm" viewBox="0 0 60 72" fill="none" aria-hidden="true">
          <defs>
            <linearGradient id="pg" x1="0" y1="0" x2="60" y2="72" gradientUnits="userSpaceOnUse">
              <stop offset="0%" stop-color="#FFF9C4"/><stop offset="50%" stop-color="#FFD700"/><stop offset="100%" stop-color="#E65100"/>
            </linearGradient>
          </defs>
          <path d="M30 69L8 23C4 14 11 4 21 4H39C49 4 56 14 52 23L30 69Z" fill="url(#pg)" stroke="#FFFFFF" stroke-width="3"/>
          <circle cx="30" cy="18" r="6.5" fill="#BF360C" stroke="#FFF9C4" stroke-width="2.5"/>
        </svg>
      </div>
      <div class="bezel">
        <div id="bulbsContainer" class="bulbs"></div>
        <div class="inner">
          <canvas id="rouletteCanvas" aria-label="عجلة روليت دبو"></canvas>
          <button id="centerSpinBtn" class="hub" type="button"><b>إبدأ</b><small>لف الآن</small></button>
        </div>
      </div>
      <div class="stand" aria-hidden="true"></div>
    </div>

    <button id="bottomSpinBtn" class="spin-btn" type="button">
      <span aria-hidden="true">🎯</span><span id="bottomSpinLabel">اضغط لإدارة العجلة</span>
    </button>
  </main>

  <footer>روليت دبو — حظاً سعيداً دائماً</footer>

  <div id="resultModal" class="modal" role="dialog" aria-modal="true" aria-labelledby="modalTitleText">
    <div id="resultCard" class="card">
      <div class="badge">✨ نتيجة روليت دبو ✨</div>
      <div class="icon-ring"><div><canvas id="modalIconCanvas" width="120" height="120"></canvas></div></div>
      <p id="modalSubtitleText">مبروك! لقد حصلت على:</p>
      <h2 id="modalTitleText">حظ أوفر</h2>
      <p id="modalNoteText"></p>
      <button id="spinAgainBtn" class="again-btn" type="button">حسناً</button>
    </div>
  </div>

<script>
(function () {
  'use strict';

  /* =====================================================================
   * إعدادات الجوائز — عدّل هنا فقط
   * label  : النص على الشريحة (كل عنصر = سطر)
   * weight : فرصة الظهور (نسبية، لا تظهر للزبون)
   * image  : مسار صورة الجائزة لاحقاً مثل 'images/iphone.png'
   * ===================================================================== */
  const PRIZES = [
    { id: 'lucky',        name: 'حظ أوفر',           label: ['حظ', 'أوفر'],           weight: 100,  isGoodLuck: true, icon: 'lucky',        image: '' },
    { id: 'cable',        name: 'كيبل شحن',          label: ['كيبل', 'شحن'],          weight: 0.1, emoji: '🔌',                             image: '' },
    { id: 'iphone',       name: 'ايفون 15 برو ماكس', label: ['ايفون 15', 'برو ماكس'], weight: 0.1, emoji: '📱',                             image: '' },
    { id: 'usbc_charger', name: 'شاحن تايب سي',      label: ['شاحن', 'تايب سي'],      weight: 30,  icon: 'usbc_charger',                    image: '' },
    { id: 'tv',           name: 'شاشة تلفاز',        label: ['شاشة', 'تلفاز'],        weight: 0.1, emoji: '📺',                             image: '' },
    { id: 'headphones',   name: 'سماعات',            label: ['سماعات'],               weight: 20,  icon: 'headphones',                      image: '' },
    { id: 'heater',       name: 'هيتر تدفئة',        label: ['هيتر', 'تدفئة'],        weight: 0.1, emoji: '🔥',                             image: '' },
    { id: 'hair_dryer',   name: 'فير شعر',           label: ['فير', 'شعر'],           weight: 0.1, emoji: '💨',                             image: '' }
  ];
  const PALETTES = [['#ff9800', '#ff6b00', '#d84315'], ['#ffd54f', '#ffa000', '#e65100']];

  const $ = (id) => document.getElementById(id);
  const wheelCanvas = $('rouletteCanvas'), wheelCtx = wheelCanvas.getContext('2d');
  const centerSpinBtn = $('centerSpinBtn'), bottomSpinBtn = $('bottomSpinBtn'), bottomSpinLabel = $('bottomSpinLabel');
  const pointerElement = $('pointerElement'), bulbsContainer = $('bulbsContainer');
  const soundBtn = $('soundBtn'), soundIcon = $('soundIcon'), soundLabel = $('soundLabel');
  const resultModal = $('resultModal'), resultCard = $('resultCard');
  const modalIconCanvas = $('modalIconCanvas'), modalIconCtx = modalIconCanvas.getContext('2d');
  const modalSubtitleText = $('modalSubtitleText'), modalTitleText = $('modalTitleText'), modalNoteText = $('modalNoteText');
  const spinAgainBtn = $('spinAgainBtn');
  const confettiCanvas = $('confettiCanvas'), confettiCtx = confettiCanvas.getContext('2d');

  let currentAngle = 0, isSpinning = false, soundEnabled = true, lastSliceIndex = -1;
  let confettiFrameId = null, audioContext = null;

  /* ------------------------- محاولة واحدة لكل مستخدم ------------------------- */
  const PLAYED_KEY = 'dabbo_roulette_played_v1';
  function getPlayed() {
    try { const v = localStorage.getItem(PLAYED_KEY); return v ? JSON.parse(v) : null; } catch (_) { return null; }
  }
  function setPlayed(prizeId) {
    try { localStorage.setItem(PLAYED_KEY, JSON.stringify({ id: prizeId, at: Date.now() })); } catch (_) {}
    try { document.cookie = PLAYED_KEY + '=' + prizeId + ';max-age=31536000;path=/;SameSite=Lax'; } catch (_) {}
  }
  function hasPlayed() {
    if (getPlayed()) return true;
    try { return document.cookie.split('; ').some((c) => c.indexOf(PLAYED_KEY + '=') === 0); } catch (_) { return false; }
  }
  function lockWheel() {
    centerSpinBtn.disabled = bottomSpinBtn.disabled = true;
    bottomSpinLabel.textContent = 'لقد استخدمت محاولتك ✔';
  }

  PRIZES.forEach((p) => {
    if (!p.image) return;
    const img = new Image();
    img.onload = () => { p._img = img; renderStaticWheel(); };
    img.src = p.image;
  });

  /* ------------------------- الصوت ------------------------- */
  function ensureAudioContext() {
    try {
      if (!audioContext) {
        const A = window.AudioContext || window.webkitAudioContext;
        if (A) audioContext = new A();
      }
      if (audioContext && audioContext.state === 'suspended') audioContext.resume();
    } catch (_) {}
  }
  function playTickTone() {
    if (!soundEnabled || !audioContext) return;
    try {
      const now = audioContext.currentTime;
      const osc = audioContext.createOscillator(), gain = audioContext.createGain();
      osc.type = 'triangle';
      osc.frequency.setValueAtTime(760, now);
      osc.frequency.exponentialRampToValueAtTime(260, now + 0.045);
      gain.gain.setValueAtTime(0.18, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.045);
      osc.connect(gain); gain.connect(audioContext.destination);
      osc.start(now); osc.stop(now + 0.05);
    } catch (_) {}
  }
  function playVictoryTone() {
    if (!soundEnabled || !audioContext) return;
    try {
      [523.25, 659.25, 783.99, 1046.5].forEach((f, i) => {
        const s = audioContext.currentTime + i * 0.085;
        const osc = audioContext.createOscillator(), gain = audioContext.createGain();
        osc.type = 'sine'; osc.frequency.setValueAtTime(f, s);
        gain.gain.setValueAtTime(0.001, s);
        gain.gain.linearRampToValueAtTime(0.22, s + 0.025);
        gain.gain.exponentialRampToValueAtTime(0.001, s + 0.45);
        osc.connect(gain); gain.connect(audioContext.destination);
        osc.start(s); osc.stop(s + 0.48);
      });
    } catch (_) {}
  }

  /* ------------------------- المصابيح (تبديل كلاس واحد فقط) ------------------------- */
  const BULB_COUNT = 24;
  function buildRimBulbs() {
    const frag = document.createDocumentFragment();
    for (let i = 0; i < BULB_COUNT; i++) {
      const a = (i / BULB_COUNT) * Math.PI * 2;
      const b = document.createElement('span');
      b.className = 'rim-bulb';
      b.style.left = (50 + Math.cos(a) * 47.6) + '%';
      b.style.top = (50 + Math.sin(a) * 47.6) + '%';
      frag.appendChild(b);
    }
    bulbsContainer.appendChild(frag);
  }
  (function blink() {
    bulbsContainer.classList.toggle('alt');
    setTimeout(blink, isSpinning ? 90 : 260);
  })();

  /* ------------------------- الأيقونات ------------------------- */
  function drawCustomSliceIcon(c, iconId, k) {
    c.save(); c.scale(k, k);
    if (iconId === 'lucky') {
      c.strokeStyle = '#fef08a'; c.lineWidth = 3.2; c.lineCap = 'round';
      c.beginPath(); c.moveTo(0, 4); c.quadraticCurveTo(3, 18, 10, 24); c.stroke();
      [[-8, -8, '#fff59d'], [8, -8, '#ffe082'], [-8, 6, '#ffe082'], [8, 6, '#fff59d']].forEach(([x, y, f]) => {
        c.beginPath(); c.arc(x, y, 8.5, 0, Math.PI * 2);
        c.fillStyle = f; c.fill(); c.lineWidth = 1.6; c.strokeStyle = '#bf360c'; c.stroke();
      });
      c.beginPath(); c.arc(0, -1, 4.2, 0, Math.PI * 2); c.fillStyle = '#ff6d00'; c.fill();
    } else if (iconId === 'usbc_charger') {
      c.fillStyle = '#e2e8f0'; c.strokeStyle = '#334155'; c.lineWidth = 1.6;
      c.fillRect(-23, -7, 7, 3); c.strokeRect(-23, -7, 7, 3);
      c.fillRect(-23, 4, 7, 3); c.strokeRect(-23, 4, 7, 3);
      c.beginPath(); c.roundRect(-16, -13, 19, 26, 5);
      c.fillStyle = '#fff'; c.fill(); c.lineWidth = 2; c.strokeStyle = '#475569'; c.stroke();
      c.beginPath(); c.moveTo(-5, -6); c.lineTo(-9, 1); c.lineTo(-5, 1); c.lineTo(-7, 7); c.lineTo(-1, -1); c.lineTo(-5, -1); c.closePath();
      c.fillStyle = '#ff6d00'; c.fill();
      c.beginPath(); c.moveTo(3, 0);
      c.bezierCurveTo(14, 0, 21, -16, 14, -20); c.bezierCurveTo(8, -23, 6, -10, 14, 14); c.bezierCurveTo(18, 22, 23, 18, 25, 12);
      c.strokeStyle = '#fffde7'; c.lineWidth = 3.2; c.lineCap = 'round'; c.stroke();
      c.beginPath(); c.roundRect(22, 6, 7, 10, 2.5);
      c.fillStyle = '#fef08a'; c.fill(); c.strokeStyle = '#334155'; c.lineWidth = 1.6; c.stroke();
    } else if (iconId === 'headphones') {
      c.beginPath(); c.arc(0, 2, 16, Math.PI * 1.08, Math.PI * 1.92);
      c.strokeStyle = '#fffde7'; c.lineWidth = 4.2; c.lineCap = 'round'; c.stroke();
      [-20, 11].forEach((x) => {
        c.beginPath(); c.roundRect(x, -4, 9, 18, 4.5);
        c.fillStyle = '#fff59d'; c.fill(); c.lineWidth = 1.8; c.strokeStyle = '#7c2d12'; c.stroke();
      });
    }
    c.restore();
  }
  function drawPrizeIcon(c, prize, r) {
    c.save();
    c.shadowColor = 'transparent'; c.shadowBlur = 0;
    if (prize._img) {
      const img = prize._img;
      c.beginPath(); c.arc(0, 0, r, 0, Math.PI * 2); c.clip();
      const s = Math.max((2 * r) / img.width, (2 * r) / img.height);
      c.drawImage(img, -img.width * s / 2, -img.height * s / 2, img.width * s, img.height * s);
    } else if (prize.icon) {
      drawCustomSliceIcon(c, prize.icon, r / 26);
    } else if (prize.emoji) {
      c.font = Math.round(r * 1.2) + 'px "Apple Color Emoji","Segoe UI Emoji","Noto Color Emoji",sans-serif';
      c.textAlign = 'center'; c.textBaseline = 'middle';
      c.fillText(prize.emoji, 0, r * 0.06);
    }
    c.restore();
  }

  /* ------------------------- رسم العجلة مرة واحدة فقط ------------------------- */
  function renderStaticWheel() {
    const size = wheelCanvas.clientWidth;
    if (!size) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    wheelCanvas.width = Math.round(size * dpr);
    wheelCanvas.height = Math.round(size * dpr);
    const c = wheelCtx;
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.clearRect(0, 0, size, size);

    const cx = size / 2, cy = size / 2, radius = size / 2 - 2;
    const n = PRIZES.length, sliceAngle = (Math.PI * 2) / n;

    for (let i = 0; i < n; i++) {
      const prize = PRIZES[i], col = PALETTES[i % PALETTES.length];
      const a0 = i * sliceAngle, mid = a0 + sliceAngle / 2;

      c.beginPath(); c.moveTo(cx, cy); c.arc(cx, cy, radius, a0, a0 + sliceAngle); c.closePath();
      const g = c.createRadialGradient(cx, cy, radius * 0.14, cx, cy, radius);
      g.addColorStop(0, col[0]); g.addColorStop(0.6, col[1]); g.addColorStop(1, col[2]);
      c.fillStyle = g; c.fill();
      c.lineWidth = 2.5; c.strokeStyle = '#fff59d'; c.stroke();

      c.save(); c.translate(cx, cy); c.rotate(mid);

      const badgeR = Math.max(15, radius * 0.135);
      c.save(); c.translate(radius * 0.77, 0); c.rotate(Math.PI / 2);
      c.beginPath(); c.arc(0, 0, badgeR, 0, Math.PI * 2); c.fillStyle = 'rgba(124,45,18,.5)'; c.fill();
      drawPrizeIcon(c, prize, badgeR * 0.9);
      c.beginPath(); c.arc(0, 0, badgeR, 0, Math.PI * 2); c.lineWidth = 2; c.strokeStyle = '#fff9c4'; c.stroke();
      c.restore();

      const textDist = radius * 0.5;
      const maxW = 2 * textDist * Math.tan(sliceAngle / 2) * 0.85;
      c.save(); c.translate(textDist, 0); c.rotate(Math.PI / 2);
      c.textAlign = 'center'; c.textBaseline = 'middle';
      let fs = Math.max(11, Math.round(radius * 0.085));
      const setFont = () => { c.font = '900 ' + fs + 'px "Cairo", sans-serif'; };
      setFont();
      const widest = () => Math.max(...prize.label.map((l) => c.measureText(l).width));
      while (widest() > maxW && fs > 8) { fs--; setFont(); }
      const lh = fs * 1.15, y0 = -((prize.label.length - 1) * lh) / 2;
      c.fillStyle = '#fff'; c.shadowColor = 'rgba(0,0,0,.6)'; c.shadowBlur = 4;
      prize.label.forEach((l, li) => c.fillText(l, 0, y0 + li * lh));
      c.restore();

      c.restore();
    }
    c.beginPath(); c.arc(cx, cy, radius, 0, Math.PI * 2);
    c.lineWidth = 4; c.strokeStyle = 'rgba(255,248,225,.65)'; c.stroke();
  }

  // الدوران عبر CSS transform (يُنفَّذ على كرت الشاشة بدون إعادة رسم)
  function applyRotation() {
    wheelCanvas.style.transform = 'translateZ(0) rotate(' + currentAngle + 'rad)';
  }

  function getSliceIndexAtPointer(angle) {
    const t = Math.PI * 2, n = PRIZES.length, arc = t / n;
    const w = ((angle % t) + t) % t;
    const p = ((1.5 * Math.PI - w) % t + t) % t;
    return Math.floor(p / arc) % n;
  }

  function pickWeightedSliceIndex() {
    const total = PRIZES.reduce((s, p) => s + Math.max(0, p.weight), 0);
    if (total <= 0) return 0;
    let r = Math.random() * total, last = 0;
    for (let i = 0; i < PRIZES.length; i++) {
      const w = Math.max(0, PRIZES[i].weight);
      if (!w) continue;
      last = i;
      if (r < w) return i;
      r -= w;
    }
    return last;
  }

  function animatePointerTick() {
    pointerElement.classList.add('tick-kick');
    setTimeout(() => pointerElement.classList.remove('tick-kick'), 60);
  }

  /* ------------------------- النتيجة ------------------------- */
  function renderModalIcon(prize) {
    const w = modalIconCanvas.width, h = modalIconCanvas.height, c = modalIconCtx;
    c.clearRect(0, 0, w, h);
    const g = c.createRadialGradient(w / 2, h / 2, 8, w / 2, h / 2, w / 2);
    g.addColorStop(0, '#ff8f00'); g.addColorStop(1, '#4a1702');
    c.fillStyle = g; c.fillRect(0, 0, w, h);
    c.save(); c.translate(w / 2, h / 2); drawPrizeIcon(c, prize, 50); c.restore();
  }

  function triggerConfetti() {
    const W = confettiCanvas.width = window.innerWidth;
    const H = confettiCanvas.height = window.innerHeight;
    const pal = ['#ffd700', '#ff6d00', '#ffab00', '#ffffff', '#ff3d00'];
    const parts = Array.from({ length: 70 }, () => ({
      x: Math.random() * W, y: Math.random() * H - H,
      w: 6 + Math.random() * 7, h: 4 + Math.random() * 5,
      vy: 3 + Math.random() * 4, vx: (Math.random() - 0.5) * 3,
      a: Math.random() * 6.28, va: (Math.random() - 0.5) * 0.16,
      col: pal[(Math.random() * pal.length) | 0]
    }));
    if (confettiFrameId) cancelAnimationFrame(confettiFrameId);
    (function step() {
      confettiCtx.clearRect(0, 0, W, H);
      let alive = 0;
      for (const p of parts) {
        p.y += p.vy; p.x += p.vx; p.a += p.va;
        if (p.y < H + 20) {
          alive++;
          confettiCtx.setTransform(Math.cos(p.a), Math.sin(p.a), -Math.sin(p.a), Math.cos(p.a), p.x, p.y);
          confettiCtx.fillStyle = p.col;
          confettiCtx.fillRect(-p.w / 2, -p.h / 2, p.w, p.h);
        }
      }
      confettiCtx.setTransform(1, 0, 0, 1, 0, 0);
      if (alive) confettiFrameId = requestAnimationFrame(step);
      else confettiCtx.clearRect(0, 0, W, H);
    })();
  }

  function openResultModal(prize) {
    if (prize.isGoodLuck) {
      modalSubtitleText.textContent = 'نتيجة الدوران في روليت دبو:';
      modalNoteText.textContent = 'شكراً لمشاركتك في روليت دبو!';
    } else {
      modalSubtitleText.textContent = 'مبروك! لقد ربحت:';
      modalNoteText.textContent = 'راجع دبو لاستلام جائزتك 🎁';
      playVictoryTone();
      triggerConfetti();
    }
    modalTitleText.textContent = prize.name;
    renderModalIcon(prize);
    resultModal.classList.add('open');
    requestAnimationFrame(() => resultCard.classList.add('show'));
  }

  function closeResultModal(cb) {
    resultCard.classList.remove('show');
    setTimeout(() => { resultModal.classList.remove('open'); if (cb) cb(); }, 160);
  }

  /* ------------------------- الدوران ------------------------- */
  function startWheelSpin() {
    if (isSpinning || hasPlayed()) return;
    isSpinning = true;
    document.body.classList.add('spinning');
    ensureAudioContext();
    centerSpinBtn.disabled = bottomSpinBtn.disabled = true;
    bottomSpinLabel.textContent = 'جاري إدارة العجلة...';

    const target = pickWeightedSliceIndex();
    setPlayed(PRIZES[target].id); // تُسجَّل المحاولة فور بدء الدوران حتى لو أُغلقت الصفحة
    const t2 = Math.PI * 2, arc = t2 / PRIZES.length;
    const inWheel = target * arc + (0.28 + Math.random() * 0.44) * arc;
    const endMod = ((1.5 * Math.PI - inWheel) % t2 + t2) % t2;
    const start = currentAngle;
    const startMod = ((start % t2) + t2) % t2;
    const delta = (6 + ((Math.random() * 3) | 0)) * t2 + (((endMod - startMod) % t2 + t2) % t2);
    const dur = 4800, t0 = performance.now();

    function frame(now) {
      const t = Math.min((now - t0) / dur, 1);
      currentAngle = start + delta * (1 - Math.pow(1 - t, 3.6));
      applyRotation();

      const idx = getSliceIndexAtPointer(currentAngle);
      if (idx !== lastSliceIndex) { lastSliceIndex = idx; playTickTone(); animatePointerTick(); }

      if (t < 1) { requestAnimationFrame(frame); return; }
      isSpinning = false;
      document.body.classList.remove('spinning');
      lockWheel();
      openResultModal(PRIZES[target]);
    }
    requestAnimationFrame(frame);
  }

  centerSpinBtn.addEventListener('click', (e) => { e.stopPropagation(); startWheelSpin(); });
  bottomSpinBtn.addEventListener('click', startWheelSpin);
  wheelCanvas.addEventListener('click', startWheelSpin);
  spinAgainBtn.addEventListener('click', () => closeResultModal());
  soundBtn.addEventListener('click', () => {
    soundEnabled = !soundEnabled;
    soundBtn.setAttribute('aria-pressed', String(soundEnabled));
    soundIcon.textContent = soundEnabled ? '🔊' : '🔇';
    soundLabel.textContent = soundEnabled ? 'الصوت مفعل' : 'الصوت مكتوم';
  });

  let resizeTimer;
  window.addEventListener('resize', () => { clearTimeout(resizeTimer); resizeTimer = setTimeout(renderStaticWheel, 150); });

  function init() {
    buildRimBulbs();
    renderStaticWheel();
    applyRotation();
    if (hasPlayed()) lockWheel();
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(renderStaticWheel);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
</script>
</body>
</html>
