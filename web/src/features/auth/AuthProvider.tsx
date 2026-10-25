import { createContext, useContext, useEffect, useState, useSyncExternalStore, type ReactNode } from 'react';
import { AuthSession } from './session';

const AuthContext = createContext<AuthSession | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session] = useState(() => new AuthSession());
  useEffect(() => {
    void session.bootstrap().then(session.notifyIdentityChanged);
    const disconnect = session.connect();
    return disconnect;
  }, [session]);
  return <AuthContext.Provider value={session}>{children}</AuthContext.Provider>;
}

export function useAuth() {
  const session = useContext(AuthContext);
  if (!session) throw new Error('AuthProvider is required.');
  const state = useSyncExternalStore(session.subscribe, session.getSnapshot);
  return { session, ...state };
}
