// 위쪽 메뉴 — 첫 화면·소개·문서 공통. 넓은 화면은 올리면 하위 문서가 펼쳐지고(CSS),
// 좁은 화면은 메뉴 버튼으로 열고 묶음 옆 화살표로 하위 문서를 연다.
(function () {
  document.querySelectorAll('.sub-toggle').forEach(function (b) {
    b.addEventListener('click', function (e) {
      e.preventDefault();
      var li = b.closest('.has-sub');
      var open = li.classList.toggle('open');
      b.setAttribute('aria-expanded', open ? 'true' : 'false');
    });
  });
  // 지금 보는 묶음은 좁은 화면 메뉴에서 처음부터 펼쳐 둔다
  document.querySelectorAll('.has-sub > a[aria-current="page"]').forEach(function (a) {
    var li = a.parentNode; li.classList.add('open');
    var b = li.querySelector('.sub-toggle'); if (b) b.setAttribute('aria-expanded', 'true');
  });
  var dt = document.querySelector('.doc-menu-toggle');
  if (dt) {
    var hdr = dt.closest('.main-header') || document.body;
    dt.addEventListener('click', function () {
      var open = hdr.classList.toggle('menu-open');
      dt.setAttribute('aria-expanded', open ? 'true' : 'false');
      dt.setAttribute('aria-label', open ? '메뉴 닫기' : '메뉴 열기');
    });
  }
})();
