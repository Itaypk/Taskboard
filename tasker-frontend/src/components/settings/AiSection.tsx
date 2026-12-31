import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { updateBoard, type Board } from '../../api';
import { getActiveLocale } from '../../i18n/format';
import { AiUsageMeter } from '../AiUsageMeter';
import { HelpTip } from '../HelpTip';
import { Toggle } from '../Toggle';
import type { SettingsAutosave } from './useSettingsAutosave';

interface Props {
  autosave: SettingsAutosave;
  /** The instance has AI of its own; without it there's no budget to show. */
  instanceAi: boolean;
  boards: Board[];
  onBoardChanged: (board: Board) => void;
}

/**
 * The account-wide AI opt-outs, one for the app's own AI and one for the assistants the user
 * connected, and how much of the AI budget is used.
 */
export function AiSection({ autosave, instanceAi, boards, onBoardChanged }: Props) {
  const { t } = useTranslation();
  const { form, update } = autosave;
  return (
    <>
      {instanceAi && (
        <div className="field">
          <label className="field__label">
            {t('settingsModal.assistant.aiAccess')}
            <HelpTip side="start" text={t('settingsModal.assistant.aiAccessHelp')} />
          </label>
          <Toggle
            checked={form.aiEnabled}
            onChange={next => update({ aiEnabled: next })}
            label={t('settingsModal.assistant.aiAccessToggle')}
            disabled={!form.aiTierGrantsAccess}
          />
          {!form.aiEnabled && <OwnedBoardsOffer setting="aiEnabled" boards={boards} onBoardChanged={onBoardChanged} />}
        </div>
      )}
      <div className="field">
        <label className="field__label">
          {t('settingsModal.assistant.externalAi')}
          <HelpTip side="start" text={t('settingsModal.assistant.externalAiHelp')} />
        </label>
        <Toggle
          checked={form.externalAiEnabled}
          onChange={next => update({ externalAiEnabled: next })}
          label={t('settingsModal.assistant.externalAiToggle')}
        />
        {!form.externalAiEnabled && <OwnedBoardsOffer setting="externalAiEnabled" boards={boards} onBoardChanged={onBoardChanged} />}
      </div>
      {instanceAi && (
        <div className="field">
          <label className="field__label">
            {t('settingsModal.assistant.aiPlan')}
            <HelpTip side="start" text={t('settingsModal.assistant.aiPlanHelp')} />
          </label>
          <AiUsageMeter />
        </div>
      )}
    </>
  );
}

interface OfferProps {
  setting: 'aiEnabled' | 'externalAiEnabled';
  boards: Board[];
  onBoardChanged: (board: Board) => void;
}

/**
 * The user's own setting covers only their own use. If they own shared boards that still allow this
 * kind of AI for the other members, say so and offer to turn it off there as well.
 */
function OwnedBoardsOffer({ setting, boards, onBoardChanged }: OfferProps) {
  const { t } = useTranslation();
  const [busy, setBusy] = useState(false);
  const open = boards.filter(b => b.role === 'OWNER' && b.memberCount > 1 && b[setting]);
  if (open.length === 0) return null;

  const turnOff = async () => {
    setBusy(true);
    try {
      for (const board of open) onBoardChanged(await updateBoard(board.id, { [setting]: false }));
    } catch (e) {
      console.error('Failed to turn AI off for a board', e); // surfaced via the global error toast
    } finally {
      setBusy(false);
    }
  };

  const names = new Intl.ListFormat(getActiveLocale(), { type: 'conjunction' }).format(open.map(b => b.name));
  return (
    <p className="settings-hint" role="status">
      {t('settingsModal.assistant.ownedBoards', { boards: names })}{' '}
      <button type="button" className="link-btn" disabled={busy} onClick={turnOff}>
        {t('settingsModal.assistant.ownedBoardsTurnOff')}
      </button>
    </p>
  );
}
