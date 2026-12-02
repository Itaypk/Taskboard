import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { clearDeadlineMutes } from '../../api';
import { composeDigestCron, parseDigestCron, type DigestDay } from '../digestCron';
import { HelpTip } from '../HelpTip';
import { Toggle } from '../Toggle';
import { digestDaysInWeekOrder, shortDayName } from './schedule';
import type { DailyDigestChannel } from '../../types';
import type { SettingsAutosave } from './useSettingsAutosave';
import styles from './SettingsSections.module.css';

interface Props {
  autosave: SettingsAutosave;
  /** The instance has AI; without it, reminders can't be written by the assistant. */
  instanceAi: boolean;
  telegramChatReady: boolean;
  /** Opens Sign-in & devices, where Telegram is linked and email verified. */
  onOpenSignIn: () => void;
}

/** One picker for the digest: off, or the channel it goes to. */
type DigestDelivery = 'OFF' | DailyDigestChannel;
const DIGEST_DELIVERIES: DigestDelivery[] = ['OFF', 'TELEGRAM', 'EMAIL'];

/** What reaches the user unprompted: the reminder before a planned task, and the daily digest. */
export function RemindersSection({ autosave, instanceAi, telegramChatReady, onOpenSignIn }: Props) {
  const { t, i18n } = useTranslation();
  const { form, update } = autosave;
  const digest = parseDigestCron(form.dailyDigestCron);
  const delivery: DigestDelivery = form.dailyDigestEnabled ? form.dailyDigestChannel : 'OFF';
  const [clearingMutes, setClearingMutes] = useState(false);
  const [mutesCleared, setMutesCleared] = useState(false);

  const toggleDigestDay = (day: DigestDay) => {
    const days = digest.days.includes(day) ? digest.days.filter(d => d !== day) : [...digest.days, day];
    // The last selected day can't be cleared (its chip is disabled); turning the digest off is "Off"'s job.
    if (days.length === 0) return;
    update({ dailyDigestCron: composeDigestCron({ ...digest, days }) });
  };

  const selectDelivery = (next: DigestDelivery) => {
    // "Off" keeps the channel, so turning the digest back on returns to it.
    update(next === 'OFF' ? { dailyDigestEnabled: false } : { dailyDigestEnabled: true, dailyDigestChannel: next });
  };

  // A channel that can't reach the user can't be picked, but stays selectable-looking while it's the current choice.
  const deliveryDisabled = (option: DigestDelivery) =>
    option !== delivery
    && ((option === 'TELEGRAM' && !telegramChatReady) || (option === 'EMAIL' && !form.emailVerified));

  const handleClearMutes = async () => {
    setClearingMutes(true);
    try {
      await clearDeadlineMutes();
      setMutesCleared(true);
    } catch (err) {
      console.error(err);
    } finally {
      setClearingMutes(false);
    }
  };

  const signInLink = (
    <button type="button" className="link-btn" onClick={onOpenSignIn}>
      {t('settingsModal.reminders.openSignIn')}
    </button>
  );

  return (
    <>
      <div className="field">
        <label className="field__label">{t('settingsModal.reminders.beforeTask')}</label>
        <Toggle
          checked={form.appReminders}
          onChange={next => update({ appReminders: next })}
          label={t('settingsModal.reminders.sendReminder')}
        />
        {form.appReminders && (
          <div className={styles.indented}>
            {telegramChatReady ? (
              <p className={styles.channelState}>
                <span className={styles.stateDot} aria-hidden="true" />
                {t('settingsModal.reminders.sentOnTelegram')}
              </p>
            ) : (
              <p className={styles.channelState}>
                <span className={`${styles.stateDot} ${styles.stateDotWarn}`} aria-hidden="true" />
                <span>{t('settingsModal.reminders.telegramUnreachable')} {signInLink}</span>
              </p>
            )}
            {instanceAi && (
              <div className={styles.toggleWithHelp}>
                <label className={styles.check}>
                  <input
                    type="checkbox"
                    checked={form.aiEnhancedReminders}
                    disabled={!form.aiEnabled}
                    onChange={e => update({ aiEnhancedReminders: e.target.checked })}
                  />
                  {t('settingsModal.assistant.remindersToggle')}
                </label>
                <HelpTip text={t('settingsModal.assistant.remindersHelp')} />
              </div>
            )}
          </div>
        )}
      </div>

      <div className="field">
        <label className="field__label" id="settings-digest-title">
          {t('settingsModal.general.dailyDigest')}
          <HelpTip text={t('settingsModal.general.dailyDigestHelp')} />
        </label>
        <div className={styles.inlineRow}>
          <span className={styles.rowLabel} id="settings-digest-send">{t('settingsModal.general.dailyDigestSend')}</span>
          <div className={styles.segmented} role="radiogroup" aria-labelledby="settings-digest-title settings-digest-send">
            {DIGEST_DELIVERIES.map(option => {
              const selected = delivery === option;
              const disabled = deliveryDisabled(option);
              return (
                <label
                  key={option}
                  className={`${styles.segment} ${selected ? styles.segmentOn : ''} ${disabled ? styles.segmentDisabled : ''}`}
                >
                  <input
                    type="radio"
                    name="settings-digest-delivery"
                    value={option}
                    checked={selected}
                    disabled={disabled}
                    onChange={() => selectDelivery(option)}
                  />
                  {t(`settingsModal.general.dailyDigestDelivery.${option}`)}
                </label>
              );
            })}
          </div>
        </div>
        {delivery === 'TELEGRAM' && !telegramChatReady && (
          <p className="settings-hint">{t('settingsModal.general.dailyDigestUnreachable')} {signInLink}</p>
        )}
        {delivery === 'OFF' && deliveryDisabled('TELEGRAM') && deliveryDisabled('EMAIL') && (
          <p className="settings-hint">{t('settingsModal.general.dailyDigestNoChannel')} {signInLink}</p>
        )}
        {delivery === 'EMAIL' && !form.emailVerified && (
          <p className="settings-hint">{t('settingsModal.general.dailyDigestEmailUnverified')} {signInLink}</p>
        )}

        {form.dailyDigestEnabled && (
          <>
            <p className={styles.subheading}>{t('settingsModal.general.dailyDigestWhen')}</p>
            <div className={styles.inlineRow}>
              <div className={styles.dayChips} role="group" aria-label={t('settingsModal.general.dailyDigestDays')}>
                {digestDaysInWeekOrder(form.weekStartDay).map(day => {
                  const selected = digest.days.includes(day);
                  return (
                    <button
                      key={day}
                      type="button"
                      className={`${styles.dayChip} ${selected ? styles.dayChipSelected : ''}`}
                      aria-pressed={selected}
                      disabled={selected && digest.days.length === 1}
                      onClick={() => toggleDigestDay(day)}
                    >
                      {shortDayName(day, i18n.language)}
                    </button>
                  );
                })}
              </div>
              <span className={styles.rowLabel}>{t('settingsModal.general.dailyDigestAt')}</span>
              <input
                aria-label={t('settingsModal.general.dailyDigestTime')}
                type="time"
                className="field__input"
                value={digest.time}
                onChange={e => e.target.value && update({ dailyDigestCron: composeDigestCron({ ...digest, time: e.target.value }) })}
              />
            </div>

            <p className={styles.subheading}>{t('settingsModal.general.dailyDigestContents')}</p>
            <div className={styles.checks}>
              {/* Not a setting: shown so the list says what a digest is, not only what it can add. */}
              <label className={`${styles.check} ${styles.checkLocked}`}>
                <input type="checkbox" checked disabled readOnly />
                {t('settingsModal.general.dailyDigestPlanned')}
                <span className={styles.checkNote}>{t('settingsModal.general.dailyDigestAlways')}</span>
              </label>
              <label className={styles.check}>
                <input
                  type="checkbox"
                  checked={form.dailyDigestDueTasks}
                  onChange={e => update({ dailyDigestDueTasks: e.target.checked })}
                />
                {t('settingsModal.general.dailyDigestDueTasks')}
              </label>
              {form.dailyDigestDueTasks && (
                <div className={styles.checkChild}>
                  <p className="settings-hint">
                    {t('settingsModal.reminders.mutedPrompt')}{' '}
                    <button
                      type="button"
                      className="link-btn"
                      onClick={handleClearMutes}
                      disabled={clearingMutes || mutesCleared}
                    >
                      {t('settingsModal.general.clearDeadlineMutes')}
                    </button>
                    <HelpTip text={t('settingsModal.general.clearDeadlineMutesHelp')} />
                  </p>
                  {mutesCleared && (
                    <p className="settings-hint" role="status">{t('settingsModal.general.deadlineMutesCleared')}</p>
                  )}
                </div>
              )}
              <div className={styles.toggleWithHelp}>
                <label className={styles.check}>
                  <input
                    type="checkbox"
                    checked={form.dailyDigestBoardChanges}
                    onChange={e => update({ dailyDigestBoardChanges: e.target.checked })}
                  />
                  {t('settingsModal.general.dailyDigestBoardChanges')}
                </label>
                <HelpTip text={t('settingsModal.general.dailyDigestBoardChangesHelp')} />
              </div>
              {form.dailyDigestBoardChanges && (
                <label className={`${styles.check} ${styles.checkChild}`}>
                  <input
                    type="checkbox"
                    checked={form.dailyDigestBoardEdits}
                    onChange={e => update({ dailyDigestBoardEdits: e.target.checked })}
                  />
                  {t('settingsModal.general.dailyDigestBoardEdits')}
                </label>
              )}
            </div>
          </>
        )}
      </div>
    </>
  );
}
