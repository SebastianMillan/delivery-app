import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable, of } from 'rxjs';
import { API_BASE_URL } from '../../../core/tokens/api-base-url.token';
import { AllergensService } from '../../allergens/services/allergens.service';
import { CategoriesService } from '../../categories/services/categories.service';
import { DrinksService } from '../../drinks/services/drinks.service';
import { FoodsService } from '../../foods/services/foods.service';
import { ProductsService } from '../../products/services/products.service';
import { RestaurantsService } from '../../restaurants/services/restaurants.service';
import { TypesService } from '../../types/services/types.service';
import { AdminCatalogEdit, AdminCatalogRow, AdminEntityDefinition, EntityKey } from '../models/admin-entity';

@Injectable({
  providedIn: 'root'
})
export class AdminEntitiesService {
  private readonly http = inject(HttpClient);
  private readonly catalogUrl = `${inject(API_BASE_URL)}/admin/catalog`;
  private readonly productsService = inject(ProductsService);
  private readonly categoriesService = inject(CategoriesService);
  private readonly allergensService = inject(AllergensService);
  private readonly typesService = inject(TypesService);
  private readonly restaurantsService = inject(RestaurantsService);
  private readonly foodsService = inject(FoodsService);
  private readonly drinksService = inject(DrinksService);

  readonly entities: readonly AdminEntityDefinition[] = [
    {
      key: 'product',
      label: 'Productos',
      icon: 'pi-box'
    },
    {
      key: 'category',
      label: 'Categorías',
      icon: 'pi-tags'
    },
    {
      key: 'allergen',
      label: 'Alérgenos',
      icon: 'pi-exclamation-triangle'
    },
    {
      key: 'type',
      label: 'Tipos',
      icon: 'pi-sitemap'
    },
    {
      key: 'restaurant',
      label: 'Restaurantes',
      icon: 'pi-shop'
    },
    {
      key: 'food',
      label: 'Comidas',
      icon: 'food'
    },
    {
      key: 'drink',
      label: 'Bebidas',
      icon: 'drink'
    }
  ] as const;

  getEntityCollection(entityKey: EntityKey): Observable<AdminCatalogRow[]> {
    switch (entityKey) {
      case 'product':
        return this.productsService.getProducts();
      case 'category':
        return this.categoriesService.getCategories();
      case 'allergen':
        return this.allergensService.getAllergens();
      case 'type':
        return this.typesService.getTypes();
      case 'restaurant':
        return this.restaurantsService.getRestaurants();
      case 'food':
        return this.foodsService.getFoods();
      case 'drink':
        return this.drinksService.getDrinks();
      default:
        return of([]);
    }
  }

  getEntityDefinition(entityKey: EntityKey): AdminEntityDefinition | undefined {
    return this.entities.find((entity) => entity.key === entityKey);
  }

  getEditable(key: EntityKey, id: number): Observable<AdminCatalogEdit> {
    return this.http.get<AdminCatalogEdit>(`${this.catalogUrl}/${key}/${id}`);
  }

  edit(key: EntityKey, id: number, fields: AdminCatalogEdit): Observable<void> {
    return this.http.put<void>(`${this.catalogUrl}/${key}/${id}`, fields);
  }

  deactivate(key: EntityKey, id: number): Observable<void> {
    return this.http.put<void>(`${this.catalogUrl}/${key}/${id}/deactivate`, null);
  }

  delete(key: EntityKey, id: number): Observable<void> {
    return this.http.delete<void>(`${this.catalogUrl}/${key}/${id}`);
  }
}
