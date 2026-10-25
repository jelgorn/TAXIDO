import { RequireRole } from '../features/auth/RequireRole';

export function CustomerLayout() { return <div data-area="customer"><RequireRole role="CUSTOMER" /></div>; }
