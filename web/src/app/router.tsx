import { Route, Routes } from 'react-router';
import { PublicLayout } from '../layouts/PublicLayout';
import { CustomerLayout } from '../layouts/CustomerLayout';
import { DriverLayout } from '../layouts/DriverLayout';
import { AdminLayout } from '../layouts/AdminLayout';
import { HomePage } from '../pages/HomePage';
import { RideShellPage } from '../pages/RideShellPage';
import { ForDriversPage } from '../pages/ForDriversPage';
import { HowItWorksPage } from '../pages/HowItWorksPage';
import { UnavailablePage } from '../pages/UnavailablePage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { RouteAnnouncer } from './RouteAnnouncer';
import { AuthProvider } from '../features/auth/AuthProvider';
import { LoginPage } from '../pages/LoginPage';
import { AccountPage } from '../pages/AccountPage';
import { RequireRole } from '../features/auth/RequireRole';
import { RegistrationPage } from '../pages/RegistrationPage';
import { VerificationPage } from '../pages/VerificationPage';
import { ProfilePage } from '../features/profile/ProfilePage';
import { BookingProvider } from '../features/booking/BookingProvider';
import { BookingDetailPage } from '../features/booking/BookingDetailPage';
import { BookingListPage } from '../features/booking/BookingListPage';
import { DispatchConsolePage } from '../features/dispatch/DispatchConsolePage';
import { DriverWorkspace } from '../features/driver/DriverWorkspace';
import { DriverDashboardPage } from '../features/driver/DriverDashboardPage';
import { DriverActivePage } from '../features/driver/DriverActivePage';
import { DriverOffersPage } from '../features/driver/DriverOffersPage';

export function AppRoutes() {
  return <AuthProvider><BookingProvider><Routes>
    <Route element={<PublicLayout />}>
      <Route index element={<HomePage />} />
      <Route path="jazda" element={<RideShellPage />} />
      <Route path="pre-vodicov" element={<ForDriversPage />} />
      <Route path="ako-to-funguje" element={<HowItWorksPage />} />
      <Route path="prihlasenie" element={<LoginPage />} />
      <Route path="registracia" element={<RegistrationPage />} />
      <Route path="overenie-emailu" element={<VerificationPage />} />
      <Route element={<CustomerLayout />}>
        <Route path="profil" element={<ProfilePage />} />
        <Route path="moje-jazdy" element={<BookingListPage />} />
        <Route path="jazdy/:bookingId" element={<BookingDetailPage />} />
      </Route>
      <Route element={<RequireRole />}><Route path="ucet" element={<AccountPage />} /></Route>
      <Route path="vodic" element={<DriverLayout />}>
        <Route element={<DriverWorkspace />}>
          <Route index element={<DriverDashboardPage />} />
          <Route path="ponuky" element={<DriverOffersPage />} />
          <Route path="aktivna-jazda" element={<DriverActivePage />} />
        </Route>
      </Route>
      <Route path="admin" element={<AdminLayout />}>
        <Route index element={<UnavailablePage title="Administráciu pripravujeme." description="Pracovná zóna bude dostupná iba oprávneným používateľom." />} />
        <Route path="dispecing" element={<DispatchConsolePage />} />
      </Route>
      <Route path="*" element={<NotFoundPage />} />
    </Route>
  </Routes><RouteAnnouncer /></BookingProvider></AuthProvider>;
}
