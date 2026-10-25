import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router';
import { AppRoutes } from './router';
import '../shared/styles/tokens.css';
import '../shared/styles/global.css';
import '../shared/styles/layouts.css';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter><AppRoutes /></BrowserRouter>
  </StrictMode>,
);
