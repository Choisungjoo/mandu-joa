import '@mantine/core/styles.css';
import { MantineProvider } from '@mantine/core';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { theme } from './theme';
import { UserApp } from './UserApp';
// Ticket 4's card styles, for the Connections and Replies cards until Stages 3 and 4 rebuild them.
import './styles.css';
import './app.css';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <MantineProvider theme={theme} defaultColorScheme="light">
      <UserApp />
    </MantineProvider>
  </StrictMode>,
);
