// 첫 화면 움직임 — 떠오르기, 숫자 세기, 터미널 타자
(function () {
  var reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  // 1. 화면에 들어오면 떠오름 (같은 줄은 조금씩 늦게)
  var io = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (!e.isIntersecting) return;
      var el = e.target, sibs = Array.prototype.filter.call(el.parentNode.children, function (c) { return c.classList.contains('reveal'); });
      el.style.transitionDelay = (Math.max(0, sibs.indexOf(el)) * 0.08) + 's';
      el.classList.add('in');
      io.unobserve(el);
    });
  }, { threshold: 0.15 });
  document.querySelectorAll('.reveal').forEach(function (el) { io.observe(el); });

  // 2. 숫자 세기
  var co = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (!e.isIntersecting) return;
      var el = e.target, to = +el.dataset.count, t0 = null, dur = reduce ? 0 : 1400;
      function step(t) {
        if (!t0) t0 = t;
        var k = dur ? Math.min(1, (t - t0) / dur) : 1;
        el.textContent = Math.round(to * (1 - Math.pow(1 - k, 3))).toLocaleString('ko-KR');
        if (k < 1) requestAnimationFrame(step);
      }
      requestAnimationFrame(step);
      co.unobserve(el);
    });
  }, { threshold: 0.6 });
  document.querySelectorAll('[data-count]').forEach(function (el) { co.observe(el); });

  // 3. 터미널 — 실제 장애 기록 세 건을 차례로 친다
  var cases = [
    [['p', '$ '], ['', 'incident --id 9'], ['', '\n'],
     ['w', '증상  '], ['', '출석·이벤트 보상이 같이 들어와야 하는데 하나가 사라짐\n'],
     ['k', '원인  '], ['', '같은 지갑 행을 락 없이 읽고 써서 나중 쓰기가 덮어씀\n'],
     ['ok', '해결  '], ['', '적립 경로도 비관적 락 (SELECT … FOR UPDATE)\n']],
    [['p', '$ '], ['', 'incident --id 18'], ['', '\n'],
     ['w', '증상  '], ['', 'AI 응답 40초 동안 DB 커넥션을 쥐고 있음\n'],
     ['k', '원인  '], ['', '가입 트랜잭션 하나가 LLM 호출까지 감쌈\n'],
     ['ok', '해결  '], ['', '가입 저장 → LLM(트랜잭션 밖) → 페르소나 저장, 22.5초 → 0초\n']],
    [['p', '$ '], ['', 'incident --id 35'], ['', '\n'],
     ['w', '증상  '], ['', '탈퇴 한 건 20분, 그동안 토큰 등록이 50초 뒤 500\n'],
     ['k', '원인  '], ['', '인덱스 없는 DELETE 가 훑은 행을 전부 잠금\n'],
     ['ok', '해결  '], ['', '인덱스 + 진행 중이면 바로 409 (50초 500 → 1초 409)\n']]
  ];
  var term = document.getElementById('term');
  if (!term) return;
  function esc(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;'); }
  function render(parts, upto) {
    var html = '', left = upto;
    for (var i = 0; i < parts.length && left > 0; i++) {
      var txt = parts[i][1].slice(0, left); left -= parts[i][1].length;
      html += parts[i][0] ? '<span class="' + parts[i][0] + '">' + esc(txt) + '</span>' : esc(txt);
    }
    term.innerHTML = html + '<span class="cursor"></span>';
  }
  function total(parts) { return parts.reduce(function (n, p) { return n + p[1].length; }, 0); }
  if (reduce) { render(cases[0], total(cases[0])); return; }
  var ci = 0;
  function play() {
    var parts = cases[ci], n = 0, len = total(parts);
    (function tick() {
      render(parts, n);
      if (n++ < len) setTimeout(tick, n < 20 ? 55 : 18);
      else setTimeout(function () { ci = (ci + 1) % cases.length; play(); }, 3200);
    })();
  }
  setTimeout(play, 900);
})();
