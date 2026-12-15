// 첫 화면 움직임 — 떠오르기, 장애 따라가기의 단계 바꾸기. 없어도 내용은 다 보인다.
(function () {
  var reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  var els = document.querySelectorAll('.fade, .rise');

  if (reduce || !('IntersectionObserver' in window)) {
    els.forEach(function (el) { el.classList.add('in'); });
  } else {
    var io = new IntersectionObserver(function (entries) {
      entries.forEach(function (e) {
        if (!e.isIntersecting) return;
        e.target.classList.add('in');
        io.unobserve(e.target);
      });
    }, { threshold: 0.2, rootMargin: '0px 0px -8% 0px' });
    els.forEach(function (el, i) {
      // 같은 묶음 안에서는 조금씩 늦게
      var prev = el.previousElementSibling;
      if (prev && (prev.classList.contains('fade'))) el.style.transitionDelay = '.12s';
      io.observe(el);
    });
  }

  // 첫 화면 폰 — 스크롤한 만큼 펼친다
  var phones = document.getElementById('phones');
  if (phones) {
    if (reduce) phones.style.setProperty('--p', 1);
    else {
      var ticking = false;
      var spread = function () {
        var r = phones.getBoundingClientRect(), vh = window.innerHeight;
        var p = Math.min(1, Math.max(0, (vh - r.top) / (vh * 0.9) - 0.25));
        phones.style.setProperty('--p', p.toFixed(3));
        ticking = false;
      };
      window.addEventListener('scroll', function () { if (!ticking) { ticking = true; requestAnimationFrame(spread); } }, { passive: true });
      spread();
    }
  }

  // 장애 따라가기 — 각 단계의 그림을 오른쪽 무대로 옮겨 붙이고, 화면 가운데 온 단계만 켠다
  var stage = document.querySelector('.stage');
  var steps = document.querySelectorAll('.step');
  if (!stage || !steps.length) return;
  var panels = [];
  steps.forEach(function (s) {
    var p = s.querySelector('.panel');
    if (!p) return;
    var c = p.cloneNode(true);
    stage.appendChild(c);
    panels.push(c);
  });
  function show(i) {
    steps.forEach(function (s, k) { s.classList.toggle('on', k === i); });
    panels.forEach(function (p, k) { p.classList.toggle('on', k === i); });
  }
  show(0);
  if (!('IntersectionObserver' in window)) return;
  var so = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (e.isIntersecting) show(+e.target.dataset.step);
    });
  }, { rootMargin: '-45% 0px -45% 0px' });
  steps.forEach(function (s) { so.observe(s); });
})();
