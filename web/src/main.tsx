import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { forgetConfiguredKioskIds } from './data/kiosk';
import './fonts.css';
import './tokens.css';

forgetConfiguredKioskIds();

const rootEl = document.getElementById('root');
if (!rootEl) {
  throw new Error('Root element #root not found');
}

createRoot(rootEl).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
