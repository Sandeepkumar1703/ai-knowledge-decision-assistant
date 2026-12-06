(function () {
  const script = document.currentScript;
  const encodedIframe = script && script.dataset.iframe;
  if (!encodedIframe) {
    console.error('The assistant embed code is missing its generated iframe markup.');
    return;
  }
  try {
    const markup = atob(encodedIframe);
    const parsed = new DOMParser().parseFromString(markup, 'text/html');
    const iframe = parsed.body.firstElementChild;
    if (parsed.body.children.length !== 1 || !iframe || iframe.tagName !== 'IFRAME') {
      throw new Error('Generated embed markup is not a single iframe.');
    }
    const layout = script.dataset.layout;
    if (layout && layout !== 'chat-widget' && layout !== 'full-width') {
      throw new Error('Generated embed markup has an unsupported layout.');
    }
    if (layout) iframe.dataset.assistantLayout = layout;
    script.replaceWith(document.importNode(iframe, true));
  } catch (error) {
    console.error('Could not render the generated assistant iframe.', error);
  }
})();
