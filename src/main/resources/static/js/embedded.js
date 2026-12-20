// Loaded in the head of the administration pages. When the app shows one beside its sidebar, the page marks itself so its
// own "Back to Cochall" and cross links (the sidebar does that job) are hidden and it fills the frame.
if (window.top !== window.self) document.documentElement.classList.add('embedded');
