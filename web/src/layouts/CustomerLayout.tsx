import { Outlet } from 'react-router';

// Layout boundary only; I02 must authorize /me before any customer data loads.
export function CustomerLayout() { return <div data-area="customer"><Outlet /></div>; }
