export type UserRole = 'ADMIN' | 'CLIENT' | 'EMPLOYEE' | 'RIDER';

export interface UserProfile {
  username: string;
  fullName: string;
  email: string | null;
  roles: UserRole[];
  createdAt: string | null;
}

export interface BrowserSession {
  accessToken: string;
  expiresAt: string;
  profile: UserProfile;
}
