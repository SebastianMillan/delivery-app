import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { EntitySectionCard } from '../../components/entity-section-card/entity-section-card';
import { AdminEntitiesService } from '../../services/admin-entities.service';

@Component({
  selector: 'app-admin-dashboard-page',
  imports: [RouterLink, EntitySectionCard],
  templateUrl: './admin-dashboard-page.html'
})
export class AdminDashboardPage {
  readonly entities = inject(AdminEntitiesService).entities;
}
