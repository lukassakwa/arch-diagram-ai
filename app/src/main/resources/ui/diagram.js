function prepareClicks() {
  document.querySelectorAll('path[data-rel]').forEach(function (path) {
    var hit = path.cloneNode(false);
    hit.removeAttribute('style');
    hit.removeAttribute('id');
    hit.setAttribute('class', 'hit');
    path.parentNode.insertBefore(hit, path.nextSibling);
  });
  document.addEventListener('click', function (event) {
    event.preventDefault();
    var arrow = event.target.closest('[data-rel]');
    var element = event.target.closest('[data-element]');
    if (arrow) {
      select('[data-rel="' + arrow.getAttribute('data-rel') + '"]:not(.hit)');
      window.app.arrow(parseInt(arrow.getAttribute('data-rel'), 10));
    } else if (element) {
      select(null);
      window.app.element(element.getAttribute('data-element'));
    }
  });
}

function select(selector) {
  document.querySelectorAll('.selected').forEach(function (e) { e.classList.remove('selected'); });
  if (selector) {
    document.querySelectorAll(selector).forEach(function (e) { e.classList.add('selected'); });
  }
}

function setDiagramZoom(zoom) {
  var svg = document.querySelector('#diagram svg');
  if (!svg) return;
  if (zoom === 1) {
    svg.style.removeProperty('width');
    svg.style.removeProperty('max-width');
    svg.style.width = naturalWidth(svg) + 'px';
    return;
  }
  var fitted = Math.min(naturalWidth(svg), document.body.clientWidth - 32);
  svg.style.setProperty('max-width', 'none', 'important');
  svg.style.setProperty('width', (fitted * zoom) + 'px', 'important');
}

function naturalWidth(svg) {
  return svg.viewBox.baseVal.width;
}

function renderSequence(text, focus) {
  var target = document.getElementById('diagram');
  mermaid.initialize({ startOnLoad: false, securityLevel: 'strict', theme: 'neutral', maxTextSize: 1000000 });
  mermaid.render('sequence', String(text)).then(function (result) {
    target.innerHTML = result.svg;
    var labels = target.querySelectorAll('.messageText');
    var lines = target.querySelectorAll('.messageLine0, .messageLine1');
    if (labels.length === lines.length) {
      labels.forEach(function (label, i) {
        label.setAttribute('data-rel', i);
        lines[i].setAttribute('data-rel', i);
      });
    }
    prepareClicks();
    var focused = target.querySelector('.messageText[data-rel="' + focus + '"]');
    if (focused) {
      select('[data-rel="' + focus + '"]:not(.hit)');
      focused.scrollIntoView({ block: 'center' });
    }
  }).catch(function (error) {
    var message = document.createElement('pre');
    message.textContent = 'Nie udało się narysować diagramu: ' + error;
    target.replaceChildren(message);
  });
}
