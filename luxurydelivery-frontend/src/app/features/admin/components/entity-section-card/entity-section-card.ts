import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AdminEntityDefinition } from '../../models/admin-entity';
import { EntityIcon } from '../entity-icon/entity-icon';

@Component({
  selector: 'app-entity-section-card',
  standalone: true,
  imports: [RouterLink, EntityIcon],
  templateUrl: './entity-section-card.html'
})
export class EntitySectionCard {
  section = input.required<AdminEntityDefinition>();
}
