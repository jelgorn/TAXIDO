import { RequireRole } from '../features/auth/RequireRole';

export function AdminLayout() { return <div data-area="admin"><RequireRole role="ADMIN" /></div>; }
