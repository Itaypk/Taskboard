import { afterEach, describe, expect, it } from 'vitest';
import { capturePrerendered, prerenderedBody, prerenderedHtml } from './prerendered';

function rootWith(html: string): HTMLElement {
    const root = document.createElement('div');
    root.innerHTML = html;
    return root;
}

describe('prerendered content page', () => {
    afterEach(() => window.history.replaceState(null, '', '/'));

    it('keeps the server-rendered markup for the path it was rendered for', () => {
        window.history.replaceState(null, '', '/terms');
        capturePrerendered(rootWith('<main><h1>Terms of Service</h1></main>'));

        expect(prerenderedHtml('/terms')).toBe('<main><h1>Terms of Service</h1></main>');
        expect(prerenderedHtml('/privacy')).toBeNull();
    });

    it('picks out the page text for the page to reuse', () => {
        window.history.replaceState(null, '', '/terms');
        capturePrerendered(rootWith('<main><article class="content-page"><header><h1>Terms</h1></header><div class="markdown-content"><p>Text</p></div></article></main>'));

        expect(prerenderedBody('/terms')).toBe('<p>Text</p>');
        expect(prerenderedBody('/privacy')).toBeNull();
    });

    it('has no page text when the document is not a content page', () => {
        window.history.replaceState(null, '', '/');
        capturePrerendered(rootWith('<div class="prerendered-landing"></div>'));

        expect(prerenderedBody('/')).toBeNull();
    });

    it('captures nothing from an empty root', () => {
        window.history.replaceState(null, '', '/terms');
        capturePrerendered(rootWith(''));

        expect(prerenderedHtml('/terms')).toBeNull();
    });
});
