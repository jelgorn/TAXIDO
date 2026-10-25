import { RequireRole } from '../features/auth/RequireRole';

export function DriverLayout() { return <div data-area="driver"><RequireRole role="DRIVER" /></div>; }
