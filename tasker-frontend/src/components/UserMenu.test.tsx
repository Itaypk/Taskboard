import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { UserMenu } from './UserMenu';

vi.mock('../auth/AuthContext', () => ({ useAuth: () => ({ state: { status: 'anonymous' } }) }));

function openMenu(props: { onOpenWhatsNew?: () => void; whatsNewUnseen?: boolean }) {
  render(<UserMenu onOpenStats={vi.fn()} onOpenSettings={vi.fn()} onOpenFeedback={vi.fn()} onSignOut={vi.fn()} {...props} />);
  fireEvent.click(screen.getByRole('button', { name: 'Account menu' }));
}

const MARK = 'New since you last looked';

describe('UserMenu', () => {
  it('opens the "What\'s new" page, unmarked when everything was seen', () => {
    const onOpenWhatsNew = vi.fn();
    openMenu({ onOpenWhatsNew });
    expect(screen.queryByRole('img', { name: MARK })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('menuitem', { name: "What's new" }));
    expect(onOpenWhatsNew).toHaveBeenCalledTimes(1);
  });

  it('marks only the menu item, not the menu button, when there is something unseen', () => {
    openMenu({ onOpenWhatsNew: vi.fn(), whatsNewUnseen: true });
    const mark = screen.getByRole('img', { name: MARK });
    expect(screen.getByRole('menuitem', { name: /What's new/ })).toContainElement(mark);
    expect(screen.getAllByRole('img')).toHaveLength(1);
  });

  it('leaves the item out when the instance hides the page', () => {
    openMenu({ whatsNewUnseen: true });
    expect(screen.queryByRole('menuitem', { name: /What's new/ })).not.toBeInTheDocument();
  });
});
