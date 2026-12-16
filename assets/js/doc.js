// 문서 페이지 꾸밈 — head_custom 의 인라인 스크립트였던 것. 문서 페이지는 테마가 HTML 줄바꿈을 지워서
// 인라인 // 주석이 뒤 코드를 통째로 주석으로 만들었다(화면에서 아무것도 안 돌던 원인). 파일로 두면 줄바꿈이 남는다
// 밝게/어둡게 — 고른 것을 기억해 다음에도 그대로
(function () {
  var KEY = 'mildo-theme';
  function apply(t) {
    if (window.jtd && jtd.setTheme) jtd.setTheme(t === 'dark' ? 'dark' : 'default');
    document.documentElement.classList.toggle('is-dark', t === 'dark');
    var b = document.querySelector('.theme-toggle');
    if (b) b.textContent = t === 'dark' ? '밝게' : '어둡게';
  }
  document.addEventListener('DOMContentLoaded', function () {
    // 읽은 만큼 위쪽에 파란 줄
    var bar = document.createElement('div');
    bar.className = 'read-bar';
    document.body.appendChild(bar);
    var onScroll = function () {
      var h = document.documentElement;
      var p = h.scrollTop / Math.max(1, h.scrollHeight - h.clientHeight);
      bar.style.transform = 'scaleX(' + Math.min(1, p) + ')';
    };
    window.addEventListener('scroll', onScroll, { passive: true });
    onScroll();

    // 「이 페이지에서」 목차 (h2 가 3개 이상일 때만). 넓은 화면은 오른쪽에 고정,
    // 좁은 화면은 오른쪽 아래 「목차」 버튼으로 연다(맨 위로 버튼 바로 위). 제목은 「—」 앞만 — 목록이 짧아야 찾는다
    var hs = document.querySelectorAll('.main-content main h2[id]');
    if (hs.length >= 3) {
      var toc = document.createElement('nav');
      toc.className = 'page-toc';
      toc.setAttribute('aria-label', '이 페이지에서');
      var html = '<p>이 페이지에서</p><ul>';
      hs.forEach(function (h) {
        var t = h.textContent.replace(/\s+/g, ' ').trim();
        var cut = t.indexOf(' — ');
        if (cut > 0) t = t.slice(0, cut);
        html += '<li><a href="#' + h.id + '" data-id="' + h.id + '">' + t.replace(/</g, '&lt;') + '</a></li>';
      });
      toc.innerHTML = html + '</ul>';
      toc.id = 'page-toc';
      document.body.appendChild(toc);
      var links = toc.querySelectorAll('a');
      var fab = document.createElement('button');
      fab.type = 'button'; fab.className = 'toc-fab';
      fab.setAttribute('aria-label', '이 페이지 목차'); fab.setAttribute('aria-controls', 'page-toc'); fab.setAttribute('aria-expanded', 'false');
      fab.innerHTML = '<svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>';
      document.body.appendChild(fab);
      var setOpen = function (open) {
        toc.classList.toggle('open', open);
        fab.setAttribute('aria-expanded', open ? 'true' : 'false');
        if (open) { var cur = toc.querySelector('a.on'); if (cur) cur.scrollIntoView({ block: 'nearest' }); }
      };
      fab.addEventListener('click', function (e) { e.stopPropagation(); setOpen(!toc.classList.contains('open')); });
      links.forEach(function (a) { a.addEventListener('click', function () { setOpen(false); }); });
      document.addEventListener('click', function (e) { if (toc.classList.contains('open') && !toc.contains(e.target)) setOpen(false); });
      document.addEventListener('keydown', function (e) { if (e.key === 'Escape') setOpen(false); });
      if ('IntersectionObserver' in window) {
        var spy = new IntersectionObserver(function (es) {
          es.forEach(function (e) {
            if (!e.isIntersecting) return;
            links.forEach(function (a) { a.classList.toggle('on', a.getAttribute('data-id') === e.target.id); });
          });
        }, { rootMargin: '-20% 0px -70% 0px' });
        hs.forEach(function (h) { spy.observe(h); });
      }
    }

    var main = document.querySelector('.main-content main');
    if (main) {
      // 맨 위 제목 구역: 상위 묶음 + 제목 + 짧은 첫 문단 + 읽는 시간
      var h1 = main.querySelector('h1');
      if (h1 && !main.querySelector('.doc-hero')) {
        var hero = document.createElement('header');
        hero.className = 'doc-hero';
        h1.parentNode.insertBefore(hero, h1);
        var crumb = document.querySelector('.breadcrumb-nav');
        if (crumb) hero.appendChild(crumb);
        var next = h1.nextElementSibling;
        hero.appendChild(h1);
        if (next && next.tagName === 'P' && next.textContent.length < 260 && !next.querySelector('img')) {
          next.classList.add('lede');
          hero.appendChild(next);
        }
        var chars = main.textContent.replace(/\s+/g, '').length;
        var secs = main.querySelectorAll('h2').length;
        var meta = document.createElement('p');
        meta.className = 'doc-meta';
        meta.textContent = '읽는 데 약 ' + Math.max(1, Math.round(chars / 600)) + '분' + (secs >= 2 ? ' · 꼭지 ' + secs + '개' : '');
        hero.appendChild(meta);
      }

      // 증상·원인·해결 같은 문단 머리말 → 색 꼬리표
      var KIND = {
        '증상': 't-bad', '문제': 't-bad', '상황': 't-bad', '함정': 't-bad',
        '원인': 't-why', '규명': 't-why', '추적': 't-why', '이유': 't-why', '배경': 't-why',
        '해결': 't-fix', '처리': 't-fix', '조치': 't-fix', '결정': 't-fix',
        '검증': 't-check', '결과': 't-check', '실험': 't-check',
        '교훈': 't-learn', '정리': 't-learn', '규칙': 't-learn', '원칙': 't-learn', '핵심': 't-learn'
      };
      main.querySelectorAll('p > strong:first-child').forEach(function (s) {
        if (s.previousSibling && s.previousSibling.nodeType === 3 && s.previousSibling.textContent.trim()) return;
        var k = s.textContent.replace(/[.:]\s*$/, '').trim();
        var kind = KIND[k] || (/^정리 /.test(k) ? 't-learn' : null);
        if (!kind) return;
        s.textContent = k;
        s.classList.add('tag', kind);
        // 정리 문단은 연한 파란 박스로
        if (kind === 't-learn' && s.parentNode.textContent.trim().length > k.length + 2) s.parentNode.classList.add('takeaway');
        var n = s.nextSibling;
        if (n && n.nodeType === 3) n.textContent = n.textContent.replace(/^\s*[—:.\-]\s*/, ' ');
      });

      // 꼭지 제목: 앞 번호는 작은 파란 머리말로, 「 — 」 뒤는 회색 덧말로
      main.querySelectorAll('h2:not(.text-delta)').forEach(function (h) {
        var t = null;
        for (var i = 0; i < h.childNodes.length; i++) {
          var c = h.childNodes[i];
          if (c.nodeType === 3 && c.textContent.trim()) { t = c; break; }
          if (c.nodeType === 1 && !c.classList.contains('anchor-heading')) break;
        }
        if (!t) return;
        var m = t.textContent.match(/^\s*([A-Z]-\d+|\d+)\.\s+/);
        if (m) {
          var num = document.createElement('span');
          num.className = 'h-num';
          num.textContent = /^\d+$/.test(m[1]) ? (m[1].length < 2 ? '0' + m[1] : m[1]) : m[1];
          h.insertBefore(num, t);
          t.textContent = t.textContent.slice(m[0].length);
        }
        var d = t.textContent.indexOf(' — ');
        if (d > 0) {
          var sub = document.createElement('span');
          sub.className = 'h-sub';
          var rest = document.createTextNode(t.textContent.slice(d));
          t.textContent = t.textContent.slice(0, d);
          sub.appendChild(rest);
          while (t.nextSibling) sub.appendChild(t.nextSibling);
          h.appendChild(sub);
        }
      });

      // 백엔드 소개 페이지만: 지표 숫자 띠, 운영 범위 카드
      if (document.documentElement.classList.contains('pg-intro')) {
        var h2s = Array.prototype.slice.call(main.querySelectorAll('h2'));
        var after = function (h, sel) {
          for (var el = h && h.nextElementSibling; el && el.tagName !== 'H2'; el = el.nextElementSibling) if (el.matches(sel)) return el;
          return null;
        };
        var hm = h2s.filter(function (h) { return h.textContent.indexOf('실운영 지표') >= 0; })[0];
        var tw = after(hm, '.table-wrapper');
        if (tw) {
          var heads = tw.querySelectorAll('thead th');
          var when = heads.length ? heads[heads.length - 1].textContent.trim() : '';
          var cells = '';
          tw.querySelectorAll('tbody tr').forEach(function (tr) {
            var tds = tr.querySelectorAll('td');
            var last = tds[tds.length - 1], big = last && last.querySelector('strong');
            if (!big) return;
            cells += '<div><dt>' + tds[0].textContent.trim() + '</dt><dd>' + big.textContent.trim() + '</dd></div>';
          });
          if (cells) {
            var band = document.createElement('div');
            band.className = 'stat-band';
            band.innerHTML = '<dl>' + cells + '</dl>' + (when ? '<p>' + when + '</p>' : '');
            tw.parentNode.insertBefore(band, tw);
          }
        }
        var hs2 = h2s.filter(function (h) { return h.textContent.indexOf('운영 범위') >= 0; })[0];
        var ul = after(hs2, 'ul');
        if (ul) {
          ul.classList.add('scope-cards');
          ul.querySelectorAll(':scope > li > strong:first-child').forEach(function (st) {
            var n = st.nextSibling;
            if (n && n.nodeType === 3) n.textContent = n.textContent.replace(/^\s*—\s*/, '');
          });
        }
      }

      // 문서 끝 「이어서 읽기」 — 왼쪽 목차 순서로 이전·다음 문서
      var navLinks = [], seen = {};
      document.querySelectorAll('.site-nav a.nav-list-link').forEach(function (a) {
        var href = a.getAttribute('href');
        if (!href || href.charAt(0) === '#' || seen[href]) return;
        seen[href] = 1; navLinks.push(a);
      });
      var actives = document.querySelectorAll('.site-nav a.nav-list-link.active');
      var cur = actives.length ? actives[actives.length - 1] : null;
      var idx = cur ? navLinks.indexOf(cur) : -1;
      if (idx >= 0) {
        var card = function (a, label, cls, go) {
          return '<a class="' + cls + '" href="' + a.getAttribute('href') + '"><span class="dn-label">' + label +
            '</span><span class="dn-title">' + a.textContent.trim().replace(/</g, '&lt;') + '</span><span class="dn-go">' + go + '</span></a>';
        };
        var html2 = '';
        if (idx > 0) html2 += card(navLinks[idx - 1], '이전 문서', 'prev', '← 읽기');
        if (idx < navLinks.length - 1) html2 += card(navLinks[idx + 1], '다음 문서', 'next', '이어서 읽기 →');
        if (html2) {
          var dn = document.createElement('nav');
          dn.className = 'doc-next';
          dn.setAttribute('aria-label', '이어서 읽기');
          dn.innerHTML = html2;
          main.appendChild(dn);
        }
      }

    }

    var b = document.createElement('button');
    b.className = 'theme-toggle';
    b.setAttribute('aria-label', '밝게/어둡게 바꾸기');
    document.body.appendChild(b);
    var t = localStorage.getItem(KEY) || 'light';
    apply(t);
    b.addEventListener('click', function () {
      t = t === 'dark' ? 'light' : 'dark';
      localStorage.setItem(KEY, t);
      apply(t);
    });
  });
})();
