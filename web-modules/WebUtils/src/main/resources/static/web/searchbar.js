// One search bar: hides the rows of its list that do not match the words and the filter rules, and orders them by the sort lines chosen.
// The rows are the children of the element whose id the bar names, in the order of the data the server wrote beside it.
class SearchBar {
    // what each kind of field can be compared with: [operator, label shown]
    static OPERATORS = {
        choice: [['is', 'equals'], ['not', 'not equals']],
        boolean: [['is', 'equals']],
        number: [['=', 'equals'], ['>=', 'at least'], ['<=', 'at most']],
        date: [['=', 'equals'], ['<', 'before'], ['>', 'after']],
        text: [['has', 'contains'], ['is', 'equals']],
    };

    constructor(root) {
        root.dataset.bound = 'true';
        this.root = root;
        this.data = JSON.parse(root.querySelector('.sf-sb-data').textContent);
        this.list = document.getElementById(this.data.id);
        this.box = root.querySelector('[data-sb-search]');
        if (this.data.reload) return this.bindReload();
        this.rows = [...this.list.children];
        this.count = root.querySelector('.sf-sb-count');
        this.empty = document.querySelector(`.sf-sb-empty[data-for="${this.data.id}"]`);
        this.data.items.forEach((item, i) => item.o = i); // where each item started, so equal ones keep the order the page drew them in
        this.texts = this.rows.map((row, i) => (this.data.items[i]?.s ?? row.textContent).replace(/\s+/g, ' ').toLowerCase());
        this.rules = []; // {field, op, value}: one line of the Filters window; one with no value yet filters nothing
        this.sorts = []; // [{by, dir}]: sort by the first, then by the next. None to begin with: the rows stay as the page drew them
        this.sortedBy = '[]'; // what the rows are sorted by now
        this.window = root.querySelector('.sf-sb-window');
        if (this.window) this.bindWindow();
        this.box.addEventListener('input', () => this.apply());
        this.apply();
    }

    // Reload mode: nothing is filtered here. A short pause after the last keystroke the endpoint is asked, and the page is told what it said:
    //   list.addEventListener('sf-search-results', event => draw(event.detail.results))   // results is the JSON answer, or null when the box is empty
    //   list.addEventListener('sf-search-failed', event => showError(event.detail.message))
    bindReload() {
        this.ticket = 0; // an answer that arrives after a newer question is dropped
        this.box.addEventListener('input', () => { clearTimeout(this.timer); this.timer = setTimeout(() => this.ask(), 250); });
        this.box.addEventListener('keydown', event => { if (event.key === 'Enter') event.preventDefault(); }); // inside a form, Enter would submit it
    }

    async ask() {
        const query = this.box.value.trim(), ticket = ++this.ticket;
        const tell = (name, detail) => { if (ticket === this.ticket) this.list.dispatchEvent(new CustomEvent(name, {detail: {query, ...detail}})); };
        if (!query) return tell('sf-search-results', {results: null});
        const url = this.data.endpoint.includes('{q}') ? this.data.endpoint.replace('{q}', encodeURIComponent(query)) : `${this.data.endpoint}${this.data.endpoint.includes('?') ? '&' : '?'}q=${encodeURIComponent(query)}`;
        try {
            const response = await fetch(url);
            if (!response.ok) throw new Error('The search did not answer. Try again in a moment.');
            tell('sf-search-results', {results: await response.json()});
        } catch (error) { tell('sf-search-failed', {message: error.message}); }
    }

    bindWindow() {
        const on = (selector, action) => this.root.querySelectorAll(selector).forEach(button => button.addEventListener('click', action));
        on('[data-sb-open]', () => { if (!this.rules.length && this.data.filters.length) this.rules.push(this.newRule()); this.drawSorts(); this.drawRules(); this.window.showModal(); });
        on('[data-sb-add]', () => { this.rules.push(this.newRule()); this.drawRules(); });
        on('[data-sb-add-sort]', () => { this.sorts.push(this.nextSort()); this.drawSorts(); this.apply(); });
        on('[data-sb-clear]', () => { this.rules = []; this.sorts = []; this.drawSorts(); this.drawRules(); this.apply(); });
        on('[data-sb-done]', () => this.window.close()); // the × in the corner and Done; a click outside the window does not close it
        this.window.addEventListener('close', () => { // however it closed, Escape included
            this.rules = this.rules.filter(rule => rule.value !== ''); // a line left empty is dropped rather than kept as a blank
            this.apply();
        });
    }

    newRule() {
        return {field: 0, op: SearchBar.OPERATORS[this.data.filters[0].kind][0][0], value: ''};
    }

    nextSort() { // the first attribute not sorted by yet, ascending unless it was declared descending
        const by = this.data.sorts.findIndex((sort, i) => !this.sorts.some(chosen => chosen.by === i)); // the Add sort button is hidden once none is left
        return {by, dir: this.data.sorts[by].desc ? 'desc' : 'asc'};
    }

    drawSorts() {
        const box = this.root.querySelector('.sf-sb-sorts');
        if (!box) return;
        box.replaceChildren(...this.sorts.map((sort, i) => this.sortLine(sort, i)));
        const add = this.root.querySelector('[data-sb-add-sort]');
        if (add) add.hidden = this.sorts.length >= this.data.sorts.length; // every attribute is in use
    }

    sortLine(sort, i) {
        const line = document.createElement('div'), label = document.createElement('span');
        line.className = 'sf-sb-sortline';
        label.className = 'sf-sb-sortlabel';
        label.textContent = i === 0 ? 'Sort by' : 'Then by';
        line.append(label);
        if (this.data.sorts.length > 1) line.append(this.pick(this.data.sorts.map((s, n) => [n, s.label]), sort.by, chosen => {
            sort.by = Number(chosen);
            sort.dir = this.data.sorts[sort.by].desc ? 'desc' : 'asc'; // a different attribute starts in its own natural direction
            this.drawSorts(); this.apply();
        }));
        line.append(this.pick([['asc', 'Ascending'], ['desc', 'Descending']], sort.dir, chosen => { sort.dir = chosen; this.apply(); }));
        line.append(this.dropButton('Remove this sort', () => { this.sorts.splice(i, 1); this.drawSorts(); this.apply(); }));
        return line;
    }

    dropButton(title, action) {
        const drop = document.createElement('button');
        drop.type = 'button'; drop.className = 'sf-sb-drop'; drop.textContent = '×'; drop.title = title;
        drop.addEventListener('click', action);
        return drop;
    }

    drawRules() {
        this.root.querySelector('.sf-sb-rules')?.replaceChildren(...this.rules.map((rule, i) => this.ruleLine(rule, i)));
    }

    ruleLine(rule, i) {
        const kind = this.data.filters[rule.field].kind;
        const line = document.createElement('div');
        line.className = 'sf-sb-rule';
        const field = this.pick(this.data.filters.map((f, n) => [n, f.label]), rule.field, chosen => { rule.field = Number(chosen); rule.op = SearchBar.OPERATORS[this.data.filters[rule.field].kind][0][0]; rule.value = ''; this.drawRules(); this.apply(); });
        const op = this.pick(SearchBar.OPERATORS[kind], rule.op, chosen => { rule.op = chosen; this.apply(); });
        line.append(field, op, this.valueInput(rule, kind), this.dropButton('Remove this filter', () => { this.rules.splice(i, 1); this.drawRules(); this.apply(); }));
        return line;
    }

    pick(options, current, onChange) { // a dropdown in the host's own style
        const select = document.createElement('select');
        select.className = this.root.dataset.selectClass;
        options.forEach(([value, label]) => select.append(new Option(label, value, false, String(value) === String(current))));
        select.addEventListener('change', () => onChange(select.value));
        return select;
    }

    valueInput(rule, kind) {
        const filter = this.data.filters[rule.field];
        if (kind === 'choice' || kind === 'boolean') {
            const options = kind === 'boolean' ? [['true', 'Yes'], ['false', 'No']] : filter.options.map(option => [option, option]);
            return this.pick([['', 'Choose'], ...options], rule.value, chosen => { rule.value = chosen; this.apply(); });
        }
        const input = document.createElement('input');
        input.type = kind === 'number' ? 'number' : kind === 'date' ? 'date' : 'text';
        input.className = this.root.dataset.inputClass;
        input.value = rule.value;
        input.addEventListener('input', () => { rule.value = input.value.trim(); this.apply(); });
        return input;
    }

    static test(kind, op, wanted, value) { // does one item's value satisfy one rule
        if (kind === 'choice') { // an item with no value is "not" anything; one with several (its skills) matches when any of them does
            const holds = Array.isArray(value) ? value.some(one => String(one) === wanted) : value !== null && String(value) === wanted;
            return holds === (op === 'is');
        }
        if (kind === 'boolean') return String(value) === wanted;
        if (value === null) return false;
        if (kind === 'number') return op === '=' ? value === Number(wanted) : op === '>=' ? value >= Number(wanted) : value <= Number(wanted);
        if (kind === 'date') return op === '=' ? value === wanted : op === '<' ? value < wanted : value > wanted;
        const text = String(value).toLowerCase(), word = wanted.toLowerCase();
        return op === 'is' ? text === word : text.includes(word);
    }

    drawChips() { // what is filtering the list, with a way to take each off
        const chips = this.root.querySelector('.sf-sb-chips');
        if (!chips) return;
        const live = this.rules.filter(rule => rule.value !== '');
        const chip = (text, remove) => {
            const one = document.createElement('span');
            one.className = 'sf-sb-chip';
            one.append(`${text} `, this.dropButton('Remove', remove));
            return one;
        };
        const items = live.map(rule => {
            const filter = this.data.filters[rule.field];
            const word = SearchBar.OPERATORS[filter.kind].find(([op]) => op === rule.op)[1];
            return chip(`${filter.label} ${word} ${filter.kind === 'boolean' ? (rule.value === 'true' ? 'Yes' : 'No') : rule.value}`, () => { this.rules = this.rules.filter(r => r !== rule); this.drawRules(); this.apply(); });
        });
        chips.replaceChildren(...items);
        const badge = this.root.querySelector('.sf-sb-badge'), inUse = live.length + (this.sorts.length ? 1 : 0); // a sort counts as one, but has no chip: it only reorders
        badge.textContent = inUse;
        badge.hidden = inUse === 0;
    }

    apply() {
        this.reorder();
        const words = this.box.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
        const live = this.rules.filter(rule => rule.value !== '');
        let shown = 0;
        this.rows.forEach((row, i) => {
            const fits = words.every(word => this.texts[i].includes(word))
                && live.every(rule => SearchBar.test(this.data.filters[rule.field].kind, rule.op, rule.value, this.data.items[i].f[rule.field]));
            row.style.display = fits ? '' : 'none';
            if (fits) shown++;
        });
        this.drawChips();
        this.count.textContent = shown < this.rows.length ? `${shown} of ${this.rows.length}` : '';
        if (this.empty) this.empty.hidden = shown > 0;
    }

    reorder() { // only when a sort line changed: moving the rows would close the ones the reader opened for no reason
        const now = JSON.stringify(this.sorts);
        if (now === this.sortedBy) return;
        this.sortedBy = now;
        const items = this.data.items, compare = (a, b) => {
            for (const {by, dir} of this.sorts) {
                const x = items[a].k[by], y = items[b].k[by];
                if (x === null || y === null) { // an item with no value goes last whichever way the list runs
                    if (x !== y) return x === null ? 1 : -1;
                    continue;
                }
                const order = SearchBar.compare(x, y);
                if (order) return dir === 'desc' ? -order : order;
            }
            return items[a].o - items[b].o; // still tied: the order the page was drawn in
        };
        const order = this.rows.map((row, i) => i).sort((a, b) => compare(a, b));
        this.rows = order.map(i => this.rows[i]);
        this.texts = order.map(i => this.texts[i]);
        this.data.items = order.map(i => items[i]);
        this.list.append(...this.rows);
    }

    static compare(a, b) { // numbers as numbers, text without regard to case or accents
        return typeof a === 'number' && typeof b === 'number' ? a - b : String(a).localeCompare(String(b), undefined, {sensitivity: 'base'});
    }
}

// a page that builds a bar after load calls new SearchBar(element) itself; the ones in the page when it loaded are bound here, once
document.querySelectorAll('.sf-searchbar:not([data-bound])').forEach(root => new SearchBar(root));
