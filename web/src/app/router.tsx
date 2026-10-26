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
        <Route path="moje-jazdy" element={<UnavailablePage title="Moje jazdy" description="Tu bude priestor pre vaše objednávky a históriu jázd." />} />
        <Route path="jazdy/:bookingId" element={<BookingDetailPage />} />
      </Route>
      <Route element={<RequireRole />}><Route path="ucet" element={<AccountPage />} /></Route>
      <Route path="vodic" element={<DriverLayout />}>
        <Route index element={<UnavailablePage title="Vodičskú zónu pripravujeme." description="Samostatný priestor pre prácu vodiča ešte nie je spustený." />} />
        <Route path="ponuky" element={<UnavailablePage title="Ponuky jázd" description="Vlastné ponuky vodiča tu sprístupníme po dokončení prihlásenia a overenia oprávnení." />} />
        <Route path="aktivna-jazda" element={<UnavailablePage title="Aktívna jazda" description="Priebeh a ovládanie aktívnej jazdy budú súčasťou vodičskej zóny." />} />
      </Route>
      <Route path="admin" element={<AdminLayout />}>
        <Route index element={<UnavailablePage title="Administráciu pripravujeme." description="Pracovná zóna bude dostupná iba oprávneným používateľom." />} />
        <Route path="dispecing" element={<UnavailablePage title="Dispečing pripravujeme." description="Prevádzkový priestor pre dispečing zatiaľ nie je sprístupnený." />} />
      </Route>
      <Route path="*" element={<NotFoundPage />} />
    </Route>
  </Routes><RouteAnnouncer /></BookingProvider></AuthProvider>;
}
