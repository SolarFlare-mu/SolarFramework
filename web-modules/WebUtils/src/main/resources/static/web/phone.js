// The phone field of templates/web/phone.html. Every copy of the fragment loads this file, so it runs once and binds every field on the page.
if (!window.sfPhone) window.sfPhone = (() => {
    const countries = JSON.parse(document.querySelector('.sf-phone-countries').textContent).map(([region, dial, name, example, shortest, longest]) => ({region, dial, name, example, shortest, longest}));
    const byRegion = Object.fromEntries(countries.map(c => [c.region, c]));
    const flag = region => `/web/flags/${region.toLowerCase()}.svg`;
    const esc = s => s.replace(/[&<>"]/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'})[ch]);

    function bind(box) {
        const button = box.querySelector('.sf-phone-country'), input = box.querySelector('.sf-phone-number'), hidden = box.querySelector('input[type=hidden]');
        const menu = box.querySelector('.sf-phone-menu'), search = menu.querySelector('.sf-phone-search'), list = menu.querySelector('.sf-phone-list');
        let country = byRegion[box.dataset.region] ?? byRegion.MU ?? countries[0];

        function sync() { // the posted value, and the browser's own refusal while the length cannot be right for this country
            let digits = input.value.replace(/\D/g, '');
            if (digits.length > country.longest && digits.startsWith('0')) digits = digits.slice(1); // a trunk 0 typed out of habit, as in 07400 123456
            hidden.value = input.dataset.international = digits ? `+${country.dial}${digits}` : '';
            const wrong = digits && (digits.length < country.shortest || digits.length > country.longest);
            input.setCustomValidity(wrong ? `That number is too ${digits.length < country.shortest ? 'short' : 'long'} for ${country.name}. Check it, or choose another country.` : '');
        }
        function choose(c) {
            country = c;
            button.querySelector('img').src = flag(c.region);
            button.querySelector('.sf-phone-dial').textContent = '+' + c.dial;
            input.placeholder = c.example;
            sync();
        }
        function draw() {
            const q = search.value.trim().toLowerCase().replace(/^\+/, '');
            list.innerHTML = countries.filter(c => !q || c.name.toLowerCase().includes(q) || String(c.dial).startsWith(q) || c.region.toLowerCase() === q)
                .map(c => `<button type="button" role="option" data-region="${c.region}"><img src="${flag(c.region)}" alt="" width="20" height="15" loading="lazy"><span>${esc(c.name)}</span><small>+${c.dial}</small></button>`).join('');
        }
        function toggle(open) {
            menu.hidden = !open;
            button.setAttribute('aria-expanded', String(open));
            if (open) { search.value = ''; draw(); search.focus(); }
        }

        button.addEventListener('click', e => { e.stopPropagation(); toggle(menu.hidden); });
        menu.addEventListener('click', e => e.stopPropagation());
        list.addEventListener('click', e => {
            const pick = e.target.closest('[data-region]');
            if (pick) { choose(byRegion[pick.dataset.region]); toggle(false); input.focus(); }
        });
        search.addEventListener('input', draw);
        search.addEventListener('keydown', e => {
            if (e.key === 'Enter') { e.preventDefault(); list.querySelector('button')?.click(); }
            if (e.key === 'Escape') { toggle(false); button.focus(); }
        });
        document.addEventListener('click', () => toggle(false));
        input.addEventListener('input', sync);
        choose(country);
    }

    const bindAll = () => document.querySelectorAll('.sf-phone:not([data-bound])').forEach(box => { box.dataset.bound = ''; bind(box); });
    document.readyState === 'loading' ? document.addEventListener('DOMContentLoaded', bindAll) : bindAll();
    return {bindAll};
})();
else window.sfPhone.bindAll();
