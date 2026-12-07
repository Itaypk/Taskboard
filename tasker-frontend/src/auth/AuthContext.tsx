import {
    createContext,
    useCallback,
    useContext,
    useEffect,
    useMemo,
    useState,
    type ReactNode,
} from 'react';
import { UNAUTHENTICATED_EVENT } from '../api';
import { applyLocale } from '../i18n';
import { type AuthUser, fetchMe, logout as logoutCall } from './authApi';
import { forgetSignIn, rememberSignIn } from './lastSignIn';
import { disableOfflineAccess, enableOfflineAccess } from '../offline/offline';

type AuthState =
    | { status: 'loading' }
    | { status: 'authenticated'; user: AuthUser }
    | { status: 'unauthenticated' };

interface AuthContextValue {
    state: AuthState;
    refresh: () => Promise<void>;
    signOut: () => Promise<void>;
    setUser: (user: AuthUser) => void;
}

const AuthContext = createContext<AuthContextValue | undefined>(undefined);

export function AuthProvider({ children }: { children: ReactNode }) {
    const [state, setState] = useState<AuthState>({ status: 'loading' });

    const refresh = useCallback(async () => {
        try {
            const user = await fetchMe();
            if (user) {
                void applyLocale(user.preferredLanguage);
                rememberSignIn(user);
                enableOfflineAccess();
                setState({ status: 'authenticated', user });
            } else {
                void disableOfflineAccess();
                setState({ status: 'unauthenticated' });
            }
        } catch {
            setState({ status: 'unauthenticated' });
        }
    }, []);

    useEffect(() => {
        let mounted = true;
        fetchMe()
            .then(user => {
                if (!mounted) return;
                // Offline access follows the session: on once it's known to be signed in, gone (with
                // its copies) once it's known not to be. A network failure says neither, so it's left.
                if (user) {
                    void applyLocale(user.preferredLanguage);
                    rememberSignIn(user);
                    enableOfflineAccess();
                } else {
                    void disableOfflineAccess();
                }
                setState(user ? { status: 'authenticated', user } : { status: 'unauthenticated' });
            })
            .catch(() => { if (mounted) setState({ status: 'unauthenticated' }); });
        const onUnauth = () => {
            void disableOfflineAccess();
            setState({ status: 'unauthenticated' });
        };
        window.addEventListener(UNAUTHENTICATED_EVENT, onUnauth);
        return () => {
            mounted = false;
            window.removeEventListener(UNAUTHENTICATED_EVENT, onUnauth);
        };
    }, []);

    const signOut = useCallback(async () => {
        // A deliberate sign-out (or account deletion, which ends here too) is not a session that
        // ended on its own: the landing page should greet whoever comes next as a new visitor.
        forgetSignIn();
        try {
            await logoutCall();
        } catch {
            /* ignore — we're logging out anyway */
        }
        await disableOfflineAccess();
        setState({ status: 'unauthenticated' });
    }, []);

    const setUser = useCallback((user: AuthUser) => {
        void applyLocale(user.preferredLanguage);
        rememberSignIn(user);
        enableOfflineAccess();
        setState({ status: 'authenticated', user });
    }, []);

    const value = useMemo(
        () => ({ state, refresh, signOut, setUser }),
        [state, refresh, signOut, setUser],
    );

    return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components
export function useAuth(): AuthContextValue {
    const ctx = useContext(AuthContext);
    if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
    return ctx;
}
