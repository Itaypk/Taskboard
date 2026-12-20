// Model + reasoning picker shared by the dev consoles (dev-planning.html, dev-quickadd.html).
// Talks to /api/dev/ai-selection (dev profile only). Overrides are instance-wide and in memory:
// they apply to every AI call on the dev instance until reset or the app restarts.
//
// Usage, once logged in:
//   DevAiSelection.mount(containerEl, api, {
//     models: [{ role: 'WEEKLY_PLANNING', label: 'Planning model' }],
//     reasoning: [{ type: 'weekly_planning', label: 'Planning reasoning' }],
//   });
// where `api(method, path, body)` is the page's own fetch helper (it carries the CSRF header).
(function () {
  const EFFORTS = ['none', 'minimal', 'low', 'medium', 'high', 'xhigh'];
  const PATH = '/api/dev/ai-selection';

  const STYLE = `
    .ai-sel { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 14px; padding: 10px 20px;
      background: #11161d; border-bottom: 1px solid #30363d; font-size: 12px; }
    .ai-sel-title { color: #8b949e; font-weight: 600; align-self: center; }
    .ai-sel label { display: flex; flex-direction: column; gap: 3px; color: #8b949e; }
    .ai-sel input, .ai-sel select { font: inherit; font-size: 12px; padding: 4px 7px; border-radius: 5px;
      border: 1px solid #30363d; background: #0d1117; color: #e6edf3; }
    .ai-sel input { inline-size: 260px; }
    .ai-sel .overridden { border-color: #d29922; color: #e3b341; }
    .ai-sel button { font: inherit; font-size: 12px; padding: 4px 10px; border-radius: 5px; cursor: pointer;
      border: 1px solid #30363d; background: #21262d; color: #c9d1d9; }
    .ai-sel-status { color: #8b949e; align-self: center; }
    .ai-sel-status.error { color: #f85149; }
  `;

  function el(tag, props, children) {
    const node = Object.assign(document.createElement(tag), props || {});
    (children || []).forEach(child => node.append(child));
    return node;
  }

  async function mount(container, api, fields) {
    if (!document.getElementById('ai-sel-style')) {
      document.head.append(el('style', { id: 'ai-sel-style', textContent: STYLE }));
    }
    container.className = 'ai-sel';
    container.textContent = '';
    const status = el('span', { className: 'ai-sel-status' });
    const inputs = [];

    function show(selection) {
      inputs.forEach(({ input, entry }) => {
        const value = entry(selection);
        input.value = value.override || '';
        input.classList.toggle('overridden', !!value.override);
        if (input.tagName === 'INPUT') {
          input.placeholder = value.configured || '(not configured)';
        } else {
          input.options[0].textContent = 'configured' + (value.configured ? ' (' + value.configured + ')' : ' (not sent)');
        }
      });
    }

    async function save(body) {
      try {
        show(await api('PUT', PATH, body));
        status.className = 'ai-sel-status';
        status.textContent = 'saved';
      } catch (e) {
        status.className = 'ai-sel-status error';
        status.textContent = e.message;
      }
    }

    const datalist = el('datalist', { id: 'ai-sel-models' });
    container.append(el('span', { className: 'ai-sel-title', textContent: 'AI' }), datalist);

    fields.models.forEach(({ role, label }) => {
      const input = el('input', { type: 'text', autocomplete: 'off' });
      input.setAttribute('list', datalist.id);
      input.addEventListener('change', () => save({ models: { [role]: input.value } }));
      inputs.push({ input, entry: selection => selection.models[role] });
      container.append(el('label', { textContent: label }, [input]));
    });

    fields.reasoning.forEach(({ type, label }) => {
      const select = el('select', {}, [el('option', { value: '' })].concat(
        EFFORTS.map(effort => el('option', { value: effort, textContent: effort }))));
      select.addEventListener('change', () => save({ reasoning: { [type]: select.value } }));
      inputs.push({ input: select, entry: selection => selection.reasoning[type] });
      container.append(el('label', { textContent: label }, [select]));
    });

    const reset = el('button', { type: 'button', textContent: 'Reset to configured' });
    reset.addEventListener('click', () => save({
      models: Object.fromEntries(fields.models.map(f => [f.role, null])),
      reasoning: Object.fromEntries(fields.reasoning.map(f => [f.type, null])),
    }));
    container.append(reset, status);

    try {
      const selection = await api('GET', PATH);
      selection.knownModels.forEach(model => datalist.append(el('option', { value: model })));
      show(selection);
    } catch (e) {
      status.className = 'ai-sel-status error';
      status.textContent = e.message;
    }
    container.style.display = '';
  }

  window.DevAiSelection = { mount };
})();
