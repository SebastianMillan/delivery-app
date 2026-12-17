export type EntityKey =
  | 'product'
  | 'category'
  | 'allergen'
  | 'type'
  | 'restaurant'
  | 'food'
  | 'drink';

export interface AdminEntityDefinition {
  key: EntityKey;
  label: string;
  icon: string;
}

export interface AdminCatalogRow {
  id: number;
  name: string;
  active?: boolean;
  activate?: boolean;
}

export interface AdminCatalogEdit {
  name: string;
  description: string | null;
  image: string | null;
  price: number | null;
  calories: number | null;
  drinkSize: string | null;
  alcoholic: boolean | null;
  rating: number | null;
  location: string | null;
  phone: string | null;
}
