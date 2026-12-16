/* Highlight sanitized code text locally; never execute snippets or load grammars remotely. */
window.QbookCode = {
  highlight(scope) {
    if (!window.hljs) return;
    scope.querySelectorAll('pre code').forEach(code => {
      if (code.dataset.highlighted || code.closest('.nohighlight,.no-highlight')) return;
      const formatted = window.QbookFormattedPython?.[code.textContent.trimEnd()];
      if (typeof formatted === 'string' && /\b(?:language|lang)-(?:python|py)\b/i.test(code.className)) code.textContent = formatted;
      const source = code.textContent;
      // Keep unusually large imported blocks responsive and readable as plain code.
      if (!source.trim() || source.length > 65536) return;
      const classes = code.className + ' ' + code.parentElement.className;
      const language = /\b(?:language|lang)-([\w+-]+)/i.exec(classes)?.[1].toLowerCase();
      if (language && (!hljs.getLanguage(language) || /^(text|txt|plaintext|plain|none)$/.test(language))) return;
      try {
        const result = language
          ? hljs.highlight(source, {language, ignoreIllegals: true})
          : hljs.highlightAuto(source, ['python', 'sql', 'cpp', 'javascript', 'json', 'bash']);
        if (!language && (!result.language || result.relevance < 3)) return;
        code.innerHTML = DOMPurify.sanitize(result.value, {ALLOWED_TAGS: ['span'], ALLOWED_ATTR: ['class']});
        if (code.textContent !== source) {code.textContent = source; return;}
        code.classList.add('hljs');
        code.dataset.highlighted = 'true';
        code.dataset.language = result.language;
      } catch (_) {
        code.textContent = source;
      }
    });
    scope.querySelectorAll('pre code').forEach(code => {
      if (code.dataset.compactIndent) return;
      // Compress only the visual width; keep real whitespace for selection and copying.
      const walker = document.createTreeWalker(code, NodeFilter.SHOW_TEXT);
      const nodes = [];
      while (walker.nextNode()) nodes.push(walker.currentNode);
      let leading = true, column = 0;
      for (const node of nodes) {
        const fragment = document.createDocumentFragment();
        let text = '', indent = '', start = column;
        const flush = () => {
          if (text) { fragment.append(document.createTextNode(text)); text = ''; }
          if (indent) {
            const guide = document.createElement('span');
            guide.className = 'code-indent';
            guide.style.width = ((column - start) / 2) + 'ch';
            guide.textContent = indent;
            fragment.append(guide);
            indent = '';
          }
        };
        for (const char of node.textContent) {
          if (leading && (char === ' ' || char === '\t')) {
            if (!indent) { flush(); start = column; }
            indent += char;
            column += char === '\t' ? 4 - column % 4 : 1;
          } else {
            flush();
            text += char;
            leading = char === '\n';
            if (leading) column = 0;
          }
        }
        flush();
        node.replaceWith(fragment);
      }
      code.dataset.compactIndent = 'true';
    });
  }
};

// Copy the displayed code exactly, including indentation and blank lines.
document.addEventListener('copy', event => {
  const selection = getSelection();
  if (!event.clipboardData || !selection || selection.isCollapsed || selection.rangeCount !== 1) return;
  const range = selection.getRangeAt(0), start = range.startContainer;
  const code = (start.nodeType === Node.ELEMENT_NODE ? start : start.parentElement)?.closest('pre code');
  if (!code || !code.contains(range.endContainer)) return;
  event.clipboardData.setData('text/plain', range.toString());
  event.preventDefault();
});
