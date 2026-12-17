export interface CustomerRestaurant {
  id: number;
  name: string;
  description: string | null;
  location: string | null;
  cuisine: string | null;
  image: string | null;
  rating: number;
  open: boolean;
  deliveryFee: number | null;
  leadMinutes: number | null;
  menu: MenuItem[];
}

export interface MenuItem {
  id: number;
  name: string;
  description: string | null;
  category: string;
  image: string | null;
  price: number;
  allergens: string[];
}
