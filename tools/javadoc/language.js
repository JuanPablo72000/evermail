// Keep the search term and the current method when switching between the static editions.
const languageLink = document.querySelector(".evermail-language");
if (languageLink) {
    const counterpart = new URL(languageLink.href);
    function updateLanguageLink() {
        counterpart.search = window.location.search;
        counterpart.hash = window.location.hash;
        languageLink.href = counterpart.href;
    }
    updateLanguageLink();
    window.addEventListener("hashchange", updateLanguageLink);
    window.addEventListener("pageshow", updateLanguageLink);
    languageLink.addEventListener("focus", updateLanguageLink);
    languageLink.addEventListener("click", updateLanguageLink);
}
