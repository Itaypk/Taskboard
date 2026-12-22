import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '../i18n';
import { fetchContentPage, markWhatsNewSeen } from '../api';
import { capturePrerendered } from '../prerendered';
import { AboutPage, FaqPage, PrivacyPage, TermsPage, WhatsNewPage } from './PolicyPage';

vi.mock('../api', () => ({ fetchContentPage: vi.fn(), markWhatsNewSeen: vi.fn(() => Promise.resolve()) }));

const auth = vi.hoisted(() => ({ status: 'anonymous' }));
vi.mock('./AuthContext', () => ({ useAuth: () => ({ state: auth }) }));

const fetchMock = vi.mocked(fetchContentPage);

function renderAt(path: string) {
  render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/terms" element={<TermsPage />} />
        <Route path="/privacy" element={<PrivacyPage />} />
        <Route path="/about" element={<AboutPage />} />
        <Route path="/whats-new" element={<WhatsNewPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('PolicyPage', () => {
  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(slug => Promise.resolve({ html: `<h2>${slug} text</h2><p><a href="/terms">Terms</a></p>` }));
  });

  afterEach(async () => {
    auth.status = 'anonymous';
    vi.mocked(markWhatsNewSeen).mockClear();
    await act(() => i18n.changeLanguage('en'));
  });

  it('shows the text the server rendered', async () => {
    renderAt('/privacy');
    expect(await screen.findByRole('heading', { name: 'privacy text' })).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledWith('privacy');
  });

  it('follows a link to another content page inside the app', async () => {
    renderAt('/privacy');
    fireEvent.click(await screen.findByRole('link', { name: 'Terms' }));
    expect(await screen.findByRole('heading', { name: 'terms text' })).toBeInTheDocument();
  });

  it('says so when the text cannot be loaded', async () => {
    fetchMock.mockRejectedValue(new Error('offline'));
    renderAt('/about');
    expect(await screen.findByRole('alert')).toHaveTextContent("Couldn't load this page.");
  });

  it('marks "What\'s new" as seen for a signed-in user only', async () => {
    renderAt('/whats-new');
    await screen.findByRole('heading', { name: 'whats-new text' });
    expect(markWhatsNewSeen).not.toHaveBeenCalled();
    cleanup();

    auth.status = 'authenticated';
    renderAt('/whats-new');
    await screen.findByRole('heading', { name: 'whats-new text' });
    expect(markWhatsNewSeen).toHaveBeenCalledTimes(1);
    // Fetched again rather than reused: this tab may predate a release.
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('reuses the text in the document on a direct load instead of fetching it', () => {
    window.history.replaceState(null, '', '/faq');
    const root = document.createElement('div');
    root.innerHTML = '<main><article class="content-page"><div class="markdown-content"><h2>From the server</h2></div></article></main>';
    capturePrerendered(root);
    window.history.replaceState(null, '', '/');

    render(
      <MemoryRouter initialEntries={['/faq']}>
        <Routes>
          <Route path="/faq" element={<FaqPage />} />
        </Routes>
      </MemoryRouter>,
    );

    expect(screen.getByRole('heading', { name: 'From the server' })).toBeInTheDocument();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('shows no English-only notice in English', () => {
    renderAt('/terms');
    expect(screen.queryByText('This page is available in English only.')).not.toBeInTheDocument();
  });

  it('says the page is English-only in another UI language', async () => {
    const ru = await import('../locales/ru/translation.json');
    i18n.addResourceBundle('ru', 'translation', ru.default, true, true);
    await act(() => i18n.changeLanguage('ru'));
    renderAt('/terms');
    expect(screen.getByText('Эта страница доступна только на английском языке.')).toBeInTheDocument();
  });
});
