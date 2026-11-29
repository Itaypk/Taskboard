import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiError, fetchHolidayRegions, updateHolidayRegions, type HolidayRegions as HolidayRegionsState } from '../api';
import { HelpTip } from './HelpTip';
import styles from './HolidayRegions.module.css';

/** Mirrors `HolidayCalendarService.MAX_REGIONS`. */
const MAX_REGIONS = 3;

/**
 * Settings › Calendar, inside the "Let the planner see my calendar" card (GitHub issue #413): the
 * countries whose official public holidays the planner sees. Each change saves on its own. A region
 * guessed from the time zone is offered when none is picked, but never turned on by itself.
 *
 * Rendered only when the instance has AI and holidays on (`holidayCalendars` in the public config).
 */
export function HolidayRegions() {
    const { t, i18n } = useTranslation();
    const [state, setState] = useState<HolidayRegionsState | null>(null);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState<string | null>(null);

    useEffect(() => {
        let cancelled = false;
        fetchHolidayRegions()
            .then(result => { if (!cancelled) setState(result); })
            .catch(e => console.error('Failed to load holiday regions', e));
        return () => { cancelled = true; };
    }, []);

    const nameOf = useMemo(() => regionNamer(i18n.language), [i18n.language]);

    if (!state) return null;

    const save = async (regions: string[]) => {
        setSaving(true);
        setError(null);
        try {
            setState(await updateHolidayRegions(regions));
        } catch (e) {
            if (!(e instanceof ApiError && e.status === 401)) setError(t('holidayRegions.failed'));
        } finally {
            setSaving(false);
        }
    };

    const choices = state.available
        .filter(code => !state.regions.includes(code))
        .map(code => ({ code, name: nameOf(code) }))
        .sort((a, b) => a.name.localeCompare(b.name, i18n.language));
    const suggestion = state.regions.length === 0 && state.suggested ? state.suggested : null;

    return (
        <div className={styles.holidays} role="group" aria-labelledby="holiday-regions-title">
            <div className={styles.header}>
                <span id="holiday-regions-title" className={styles.title}>{t('holidayRegions.title')}</span>
                <HelpTip text={t('holidayRegions.help')} />
            </div>

            <div className={styles.controls}>
                {state.regions.map(code => (
                    <span key={code} className={styles.chip}>
                        {nameOf(code)}
                        <button
                            type="button"
                            className={styles.chipRemove}
                            aria-label={t('holidayRegions.remove', { name: nameOf(code) })}
                            disabled={saving}
                            onClick={() => void save(state.regions.filter(r => r !== code))}
                        >
                            ×
                        </button>
                    </span>
                ))}
                {state.regions.length < MAX_REGIONS && (
                    <select
                        className={`field__select ${styles.picker}`}
                        aria-label={t('holidayRegions.add')}
                        value=""
                        disabled={saving}
                        onChange={e => { if (e.target.value) void save([...state.regions, e.target.value]); }}
                    >
                        <option value="">{t('holidayRegions.add')}</option>
                        {choices.map(({ code, name }) => <option key={code} value={code}>{name}</option>)}
                    </select>
                )}
                {suggestion && (
                    <button type="button" className="link-btn" disabled={saving} onClick={() => void save([suggestion])}>
                        {t('holidayRegions.suggest', { name: nameOf(suggestion) })}
                    </button>
                )}
            </div>

            {state.regions.length >= MAX_REGIONS && <p className="settings-hint">{t('holidayRegions.limit', { max: MAX_REGIONS })}</p>}
            {error && <p className="settings-error">{error}</p>}
        </div>
    );
}

/** Region names in the UI language; the code itself where the browser doesn't know one. */
function regionNamer(language: string): (code: string) => string {
    let names: Intl.DisplayNames | null = null;
    try {
        names = new Intl.DisplayNames([language, 'en'], { type: 'region' });
    } catch {
        // An old browser without Intl.DisplayNames: show codes.
    }
    return code => {
        try {
            return names?.of(code) ?? code;
        } catch {
            return code;
        }
    };
}
