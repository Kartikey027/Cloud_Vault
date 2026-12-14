import { Navigate, createBrowserRouter, type RouteObject } from 'react-router';
import { GuestOnly } from '../features/auth/GuestOnly';
import { RegisterPage } from '../features/auth/RegisterPage';
import { RequireAuth } from '../features/auth/RequireAuth';
import { SignInPage } from '../features/auth/SignInPage';
import { DrivePage } from '../features/drive/DrivePage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { RouteErrorPage } from '../pages/RouteErrorPage';
import { AppLayout } from './layout/AppLayout';
import { AuthLayout } from './layout/AuthLayout';

/** The routes of the app. Tests build a memory router from the same list. */
export const routes: RouteObject[] = [
  {
    path: '/',
    errorElement: <RouteErrorPage />,
    children: [
      { index: true, element: <Navigate to="/drive" replace /> },
      {
        element: <GuestOnly />,
        children: [
          {
            element: <AuthLayout />,
            children: [
              { path: 'sign-in', element: <SignInPage /> },
              { path: 'register', element: <RegisterPage /> },
            ],
          },
        ],
      },
      {
        element: <RequireAuth />,
        children: [
          {
            element: <AppLayout />,
            children: [
              { path: 'drive', element: <DrivePage /> },
              // The API names the root folder `root`; the app's own address for it is `/drive`.
              { path: 'drive/root', element: <Navigate to="/drive" replace /> },
              { path: 'drive/:folderId', element: <DrivePage /> },
            ],
          },
        ],
      },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
];

export function createAppRouter() {
  return createBrowserRouter(routes);
}
