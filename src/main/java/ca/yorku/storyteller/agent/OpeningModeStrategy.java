package ca.yorku.storyteller.agent;

/**
 * Frames the first passage of a new story: the narrator sets the opening scene from the scenario's
 * opening situation before the user's character has acted. It is used only by
 * {@link StoryAgent#openStory}, so it is not one of the modes the user can pick.
 *
 * <p>Features: F01 (Stage 3 change: opening narration).
 * <p>Patterns: Strategy (Concrete strategy).
 */
public class OpeningModeStrategy implements InputModeStrategy {

    @Override
    public String getName() {
        return "Opening";
    }

    @Override
    public String frame(String openingSituation) {
        return "The story is just beginning. Write its opening passage: set the scene from this opening situation "
                + "and bring the world to life around the user's character.\n" + openingSituation.strip()
                + "\nWrite in the same person and tense as the opening situation (usually \"you\", present tense), "
                + "as the turns that follow will be. The user's character has not acted yet, so do not have them do, "
                + "say, decide or feel anything beyond what the situation already states. End at a moment where the "
                + "user can take the first turn.";
    }
}
