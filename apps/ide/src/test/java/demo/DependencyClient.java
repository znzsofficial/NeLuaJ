package demo;

public class DependencyClient extends RequiredBase {
    public OptionalProvider conditionalFeature;
}

class RequiredBase {}
class OptionalProvider {}
