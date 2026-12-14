// One-time login link: continue automatically. Link previews and prefetchers do not run
// scripts, so the token is still consumed only by a real browser.
const form = document.querySelector('form[action="/auth"]');
if (form) form.submit();
